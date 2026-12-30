/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information regarding copyright ownership.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Apache License, Version 2.0 which is available at
 * https://www.apache.org/licenses/LICENSE-2.0.
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package org.eclipse.tractusx.edc.dataplane.kafka.acl;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.CreateAclsResult;
import org.apache.kafka.clients.admin.DeleteAclsResult;
import org.apache.kafka.common.acl.AccessControlEntry;
import org.apache.kafka.common.acl.AccessControlEntryFilter;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclBindingFilter;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.acl.AclPermissionType;
import org.apache.kafka.common.resource.PatternType;
import org.apache.kafka.common.resource.ResourcePattern;
import org.apache.kafka.common.resource.ResourcePatternFilter;
import org.apache.kafka.common.resource.ResourceType;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.result.Result;
import org.eclipse.edc.spi.security.Vault;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;

/**
 * Manages the broker ACLs that let a consumer read the topic behind a {@code KafkaBroker} asset,
 * for as long as its transfer is running.
 *
 * <p>The ACLs granted for a transfer are derived from (OAuth subject, topic, consumer-group prefix).
 * The subject comes from the token minted with the OAuth client <em>of the asset</em>, which is the
 * same for every transfer of that asset, so its transfers <em>share</em> bindings and the broker stores
 * each of them once: two transfers of one consumer share all three, two consumers (each with its own
 * group prefix) share the ones on the topic. Two consequences drive the design of this class:
 *
 * <ul>
 *   <li>Deleting every binding of a transfer when it ends also revokes access for the other transfers
 *       still running on the same asset — including the next transfer a consumer opens to renew its
 *       short-lived token, which would cut itself off.</li>
 *   <li>Which bindings belong to which transfer must outlive the runtime: if it were kept in memory,
 *       a data plane restart would leave the bindings behind on the broker forever, and the consumer
 *       would keep reading with no contract in place.</li>
 * </ul>
 *
 * <p>Both are solved by keeping two records in the vault, which this extension already uses for the
 * tokens it mints:
 *
 * <ul>
 *   <li>{@code kafka-acl-grant-<transferProcessId>} — the subject, topic and group prefix granted to
 *       that transfer, so the bindings can be rebuilt on revocation without any in-memory state.</li>
 *   <li>{@code kafka-acl-holders-<oauthSubject>} — the ids of the transfers currently running for that
 *       subject. When one ends, only the bindings none of the others needs are deleted.</li>
 * </ul>
 */
public class KafkaAclServiceImpl implements KafkaAclService {

    private static final String GRANT_PREFIX = "kafka-acl-grant-";
    private static final String HOLDERS_PREFIX = "kafka-acl-holders-";
    private static final String SEPARATOR = "\n";
    private static final String HOLDER_SEPARATOR = ",";

    private final Properties kafkaProperties;
    private final Monitor monitor;
    private final AdminClientFactory adminClientFactory;
    private final Vault vault;
    /**
     * One lock per OAuth subject. It covers the broker call as well as the records: otherwise a transfer
     * starting while another one ends could be granted bindings that are about to be deleted.
     */
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    public KafkaAclServiceImpl(Properties kafkaProperties, Monitor monitor, Vault vault) {
        this(kafkaProperties, monitor, vault, new DefaultAdminClientFactory());
    }

    public KafkaAclServiceImpl(Properties kafkaProperties, Monitor monitor, Vault vault, AdminClientFactory adminClientFactory) {
        this.kafkaProperties = kafkaProperties;
        this.monitor = monitor;
        this.vault = vault;
        this.adminClientFactory = adminClientFactory;
    }

    @Override
    public Result<Void> createAclsForSubject(String oauthSubject, String topicName, String groupPrefix, String transferProcessId) {
        monitor.debug("Creating ACLs for OAuth subject: %s, topic: %s, groupPrefix: %s, transferProcessId: %s"
                .formatted(oauthSubject, topicName, groupPrefix, transferProcessId));

        Grant grant = new Grant(oauthSubject, topicName, groupPrefix);
        synchronized (lockFor(oauthSubject)) {
            try (Admin adminClient = adminClientFactory.createAdmin(kafkaProperties)) {
                CreateAclsResult result = adminClient.createAcls(buildAclBindings(grant));
                result.all().get();

                // Recorded only after the broker accepted them, so a failed creation leaves nothing behind
                vault.storeSecret(GRANT_PREFIX + transferProcessId, grant.serialize());
                Set<String> holders = readHolders(oauthSubject);
                holders.add(transferProcessId);
                storeHolders(oauthSubject, holders);

                monitor.debug("Successfully created ACLs for OAuth subject: %s, topic: %s, transferProcessId: %s"
                        .formatted(oauthSubject, topicName, transferProcessId));
                return Result.success();

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                String message = "Interrupted while creating ACLs for subject: %s".formatted(oauthSubject);
                monitor.severe(message, e);
                return failure(message, e);
            } catch (ExecutionException e) {
                String message = "Failed to create ACLs for OAuth subject: %s".formatted(oauthSubject);
                monitor.severe(message, e);
                return failure(message, e);
            }
        }
    }

    @Override
    public Result<Void> revokeAclsForTransferProcess(String transferProcessId) {
        monitor.debug("Revoking ACLs for transferProcessId: %s".formatted(transferProcessId));

        String grantKey = GRANT_PREFIX + transferProcessId;
        String stored = vault.resolveSecret(grantKey);
        if (stored == null) {
            monitor.debug("No ACLs found for transferProcessId: %s".formatted(transferProcessId));
            return Result.success();
        }
        Grant grant = Grant.parse(stored);
        if (grant == null) {
            monitor.warning("Malformed ACL record for transferProcessId %s, dropping it".formatted(transferProcessId));
            vault.deleteSecret(grantKey);
            return Result.success();
        }

        synchronized (lockFor(grant.oauthSubject())) {
            Set<String> holders = readHolders(grant.oauthSubject());
            holders.remove(transferProcessId);

            Set<AclBinding> unused = new LinkedHashSet<>(buildAclBindings(grant));
            for (String holder : holders) {
                Grant other = readGrant(holder);
                if (other != null) {
                    // Deleting these would cut off a transfer that is still running
                    buildAclBindings(other).forEach(unused::remove);
                }
            }

            if (unused.isEmpty()) {
                monitor.debug("All ACLs for topic %s are still used by other transfers, not revoking (transferProcessId: %s)"
                        .formatted(grant.topicName(), transferProcessId));
            } else {
                Result<Void> result = deleteAcls(unused, "transferProcessId: %s".formatted(transferProcessId));
                if (result.failed()) {
                    // The records stay, so that the revocation can be retried
                    return result;
                }
            }
            storeHolders(grant.oauthSubject(), holders);
            vault.deleteSecret(grantKey);
            return Result.success();
        }
    }

    @Override
    public Result<Void> revokeAclsForSubject(String oauthSubject, String topicName, String groupPrefix) {
        monitor.debug("Revoking ACLs for OAuth subject: %s, topic: %s, groupPrefix: %s".formatted(oauthSubject, topicName, groupPrefix));

        // Unconditional: this is the "the asset is gone" path, not the end of one transfer
        Grant grant = new Grant(oauthSubject, topicName, groupPrefix);
        synchronized (lockFor(oauthSubject)) {
            Result<Void> result = deleteAcls(buildAclBindings(grant),
                    "OAuth subject: %s, topic: %s".formatted(oauthSubject, topicName));
            if (result.failed()) {
                return result;
            }
            Set<String> holders = readHolders(oauthSubject);
            for (String transferProcessId : List.copyOf(holders)) {
                if (grant.equals(readGrant(transferProcessId))) {
                    vault.deleteSecret(GRANT_PREFIX + transferProcessId);
                    holders.remove(transferProcessId);
                }
            }
            storeHolders(oauthSubject, holders);
            return result;
        }
    }

    private Result<Void> deleteAcls(Collection<AclBinding> aclBindings, String what) {
        try (Admin adminClient = adminClientFactory.createAdmin(kafkaProperties)) {
            Collection<AclBindingFilter> aclFilters = toAclBindingFilters(aclBindings);
            DeleteAclsResult result = adminClient.deleteAcls(aclFilters);
            result.all().get();

            monitor.debug("Successfully revoked ACLs for %s".formatted(what));
            return Result.success();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            String message = "Interrupted while revoking ACLs for %s".formatted(what);
            monitor.severe(message, e);
            return failure(message, e);
        } catch (ExecutionException e) {
            String message = "Failed to revoke ACLs for %s".formatted(what);
            monitor.severe(message, e);
            return failure(message, e);
        }
    }

    private Object lockFor(String oauthSubject) {
        return locks.computeIfAbsent(oauthSubject, k -> new Object());
    }

    private @Nullable Grant readGrant(String transferProcessId) {
        String stored = vault.resolveSecret(GRANT_PREFIX + transferProcessId);
        Grant grant = stored == null ? null : Grant.parse(stored);
        if (grant == null) {
            monitor.warning("Missing or malformed ACL record for transferProcessId %s".formatted(transferProcessId));
        }
        return grant;
    }

    private Set<String> readHolders(String oauthSubject) {
        String stored = vault.resolveSecret(HOLDERS_PREFIX + oauthSubject);
        Set<String> holders = new LinkedHashSet<>();
        if (stored != null && !stored.isBlank()) {
            holders.addAll(List.of(stored.split(HOLDER_SEPARATOR)));
        }
        return holders;
    }

    private void storeHolders(String oauthSubject, Set<String> holders) {
        if (holders.isEmpty()) {
            vault.deleteSecret(HOLDERS_PREFIX + oauthSubject);
        } else {
            vault.storeSecret(HOLDERS_PREFIX + oauthSubject, String.join(HOLDER_SEPARATOR, holders));
        }
    }

    private @NotNull Result<Void> failure(String message, Exception e) {
        return Result.failure("%s: %s".formatted(message, e.getMessage()));
    }

    private Collection<AclBinding> buildAclBindings(Grant grant) {
        String principal = "User:" + grant.oauthSubject();
        ResourcePattern topicResource = new ResourcePattern(ResourceType.TOPIC, grant.topicName(), PatternType.LITERAL);
        ResourcePattern groupResource = new ResourcePattern(ResourceType.GROUP, grant.groupPrefix(), PatternType.PREFIXED);

        return List.of(
                new AclBinding(topicResource, new AccessControlEntry(principal, "*", AclOperation.READ, AclPermissionType.ALLOW)),
                new AclBinding(topicResource, new AccessControlEntry(principal, "*", AclOperation.DESCRIBE, AclPermissionType.ALLOW)),
                new AclBinding(groupResource, new AccessControlEntry(principal, "*", AclOperation.READ, AclPermissionType.ALLOW))
        );
    }

    private Collection<AclBindingFilter> toAclBindingFilters(Collection<AclBinding> aclBindings) {
        Collection<AclBindingFilter> filters = new ArrayList<>();
        for (AclBinding b : aclBindings) {
            filters.add(new AclBindingFilter(
                    new ResourcePatternFilter(b.pattern().resourceType(), b.pattern().name(), b.pattern().patternType()),
                    new AccessControlEntryFilter(b.entry().principal(), b.entry().host(), b.entry().operation(), b.entry().permissionType())
            ));
        }
        return filters;
    }

    /** What was granted to one transfer: enough to rebuild its bindings. */
    private record Grant(String oauthSubject, String topicName, String groupPrefix) {

        static @Nullable Grant parse(String stored) {
            String[] parts = stored.split(SEPARATOR, -1);
            return parts.length == 3 ? new Grant(parts[0], parts[1], parts[2]) : null;
        }

        String serialize() {
            return String.join(SEPARATOR, oauthSubject, topicName, groupPrefix);
        }
    }
}

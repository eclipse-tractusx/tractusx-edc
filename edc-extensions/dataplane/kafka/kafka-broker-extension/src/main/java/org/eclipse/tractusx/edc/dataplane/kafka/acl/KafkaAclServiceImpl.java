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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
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
 * same for every transfer of that asset, so two transfers of the same asset produce <em>identical</em>
 * ACL bindings and the broker stores them once. Two consequences drive the design of this class:
 *
 * <ul>
 *   <li>Deleting those bindings when one transfer ends also revokes access for every other transfer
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
 *   <li>{@code kafka-acl-holders-<hash>} — the transfers currently holding one set of bindings. The
 *       bindings are deleted from the broker only when the last holder is gone.</li>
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
    /** Guards read-modify-write of one holders record within this runtime. */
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

        try (Admin adminClient = adminClientFactory.createAdmin(kafkaProperties)) {
            Collection<AclBinding> aclBindings = buildAclBindings(oauthSubject, topicName, groupPrefix);
            CreateAclsResult result = adminClient.createAcls(aclBindings);
            result.all().get();

            // Recorded only after the broker accepted them, so a failed creation leaves nothing behind
            vault.storeSecret(GRANT_PREFIX + transferProcessId, String.join(SEPARATOR, oauthSubject, topicName, groupPrefix));
            String holdersKey = holdersKey(oauthSubject, topicName, groupPrefix);
            synchronized (lockFor(holdersKey)) {
                Set<String> holders = readHolders(holdersKey);
                holders.add(transferProcessId);
                vault.storeSecret(holdersKey, String.join(HOLDER_SEPARATOR, holders));
            }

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

    @Override
    public Result<Void> revokeAclsForTransferProcess(String transferProcessId) {
        monitor.debug("Revoking ACLs for transferProcessId: %s".formatted(transferProcessId));

        String grantKey = GRANT_PREFIX + transferProcessId;
        String grant = vault.resolveSecret(grantKey);
        if (grant == null) {
            monitor.debug("No ACLs found for transferProcessId: %s".formatted(transferProcessId));
            return Result.success();
        }
        String[] parts = grant.split(SEPARATOR, -1);
        if (parts.length != 3) {
            monitor.warning("Malformed ACL record for transferProcessId %s, dropping it".formatted(transferProcessId));
            vault.deleteSecret(grantKey);
            return Result.success();
        }
        String oauthSubject = parts[0];
        String topicName = parts[1];
        String groupPrefix = parts[2];

        String holdersKey = holdersKey(oauthSubject, topicName, groupPrefix);
        boolean stillInUse;
        synchronized (lockFor(holdersKey)) {
            Set<String> holders = readHolders(holdersKey);
            holders.remove(transferProcessId);
            stillInUse = !holders.isEmpty();
            if (stillInUse) {
                vault.storeSecret(holdersKey, String.join(HOLDER_SEPARATOR, holders));
            } else {
                vault.deleteSecret(holdersKey);
            }
        }
        vault.deleteSecret(grantKey);

        if (stillInUse) {
            // Deleting them now would cut off the other transfers: the bindings are the very same ones
            monitor.debug("ACLs for topic %s are still used by other transfers, not revoking (transferProcessId: %s)"
                    .formatted(topicName, transferProcessId));
            return Result.success();
        }

        return deleteAcls(buildAclBindings(oauthSubject, topicName, groupPrefix),
                "transferProcessId: %s".formatted(transferProcessId));
    }

    @Override
    public Result<Void> revokeAclsForSubject(String oauthSubject, String topicName, String groupPrefix) {
        monitor.debug("Revoking ACLs for OAuth subject: %s, topic: %s, groupPrefix: %s".formatted(oauthSubject, topicName, groupPrefix));

        // Unconditional: this is the "the asset is gone" path, not the end of one transfer
        String holdersKey = holdersKey(oauthSubject, topicName, groupPrefix);
        synchronized (lockFor(holdersKey)) {
            for (String transferProcessId : readHolders(holdersKey)) {
                vault.deleteSecret(GRANT_PREFIX + transferProcessId);
            }
            vault.deleteSecret(holdersKey);
        }
        return deleteAcls(buildAclBindings(oauthSubject, topicName, groupPrefix),
                "OAuth subject: %s, topic: %s".formatted(oauthSubject, topicName));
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

    private Object lockFor(String key) {
        return locks.computeIfAbsent(key, k -> new Object());
    }

    private Set<String> readHolders(String holdersKey) {
        String stored = vault.resolveSecret(holdersKey);
        Set<String> holders = new LinkedHashSet<>();
        if (stored != null && !stored.isBlank()) {
            Arrays.stream(stored.split(HOLDER_SEPARATOR))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .forEach(holders::add);
        }
        return holders;
    }

    /** One vault key per set of bindings. Hashed because topics and DIDs do not make good key names. */
    private String holdersKey(String oauthSubject, String topicName, String groupPrefix) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(String.join(SEPARATOR, oauthSubject, topicName, groupPrefix).getBytes(StandardCharsets.UTF_8));
            return HOLDERS_PREFIX + HexFormat.of().formatHex(hash).substring(0, 40);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private @NotNull Result<Void> failure(String message, Exception e) {
        return Result.failure("%s: %s".formatted(message, e.getMessage()));
    }

    private Collection<AclBinding> buildAclBindings(String oauthSubject, String topicName, String groupPrefix) {
        String principal = "User:" + oauthSubject;
        ResourcePattern topicResource = new ResourcePattern(ResourceType.TOPIC, topicName, PatternType.LITERAL);
        ResourcePattern groupResource = new ResourcePattern(ResourceType.GROUP, groupPrefix, PatternType.PREFIXED);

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
}

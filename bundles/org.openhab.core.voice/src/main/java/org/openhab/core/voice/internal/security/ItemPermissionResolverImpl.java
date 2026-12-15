/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.voice.internal.security;

import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.voice.internal.VoiceConfigurationConstants;
import org.openhab.core.voice.security.ItemPermission;
import org.openhab.core.voice.security.ItemPermissionResolver;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Implementation of {@link ItemPermissionResolver}.
 *
 * @author Florian Hotze - Initial contribution
 */
@Component(service = ItemPermissionResolver.class, configurationPid = VoiceConfigurationConstants.CONFIGURATION_PID)
@NonNullByDefault
public class ItemPermissionResolverImpl implements ItemPermissionResolver {
    private final Logger logger = LoggerFactory.getLogger(ItemPermissionResolverImpl.class);

    private final ItemRegistry itemRegistry;
    private final MetadataRegistry metadataRegistry;

    private final Set<Runnable> listeners = ConcurrentHashMap.newKeySet();

    private volatile ItemPermission implicitPermission = ItemPermission.READ_WRITE;

    private final RegistryChangeListener<Item> itemRegistryChangeListener = new RegistryChangeListener<>() {
        @Override
        public void added(Item element) {
            notifyListeners();
        }

        @Override
        public void removed(Item element) {
            notifyListeners();
        }

        @Override
        public void updated(Item oldElement, Item element) {
            notifyListeners();
        }
    };

    private final RegistryChangeListener<Metadata> voiceSystemMetadataChangeListener = new RegistryChangeListener<>() {
        @Override
        public void added(Metadata element) {
            notifyIfVoiceSystemMetadata(element);
        }

        @Override
        public void removed(Metadata element) {
            notifyIfVoiceSystemMetadata(element);
        }

        @Override
        public void updated(Metadata oldElement, Metadata element) {
            notifyIfVoiceSystemMetadata(element);
        }

        private void notifyIfVoiceSystemMetadata(Metadata metadata) {
            if (metadata.getUID().getNamespace().equals(VOICE_SYSTEM_NAMESPACE)) {
                notifyListeners();
            }
        }
    };

    @Activate
    public ItemPermissionResolverImpl(final @Reference ItemRegistry itemRegistry,
            final @Reference MetadataRegistry metadataRegistry, Map<String, Object> config) {
        this.itemRegistry = itemRegistry;
        this.metadataRegistry = metadataRegistry;
        this.itemRegistry.addRegistryChangeListener(itemRegistryChangeListener);
        this.metadataRegistry.addRegistryChangeListener(voiceSystemMetadataChangeListener);

        processConfig(config);
    }

    private void processConfig(Map<String, Object> config) {
        String implicitItemPermissionStr = ConfigParser.valueAsOrElse(
                config.get(VoiceConfigurationConstants.CONFIG_IMPLICIT_ITEM_PERMISSION), String.class,
                VoiceConfigurationConstants.DEFAULT_IMPLICIT_ITEM_ACCESS.name());
        try {
            this.implicitPermission = ItemPermission.valueOf(implicitItemPermissionStr);
        } catch (IllegalArgumentException e) {
            logger.warn("Invalid implicitItemPermission value '{}', using {}", implicitItemPermissionStr,
                    VoiceConfigurationConstants.DEFAULT_IMPLICIT_ITEM_ACCESS);
            this.implicitPermission = VoiceConfigurationConstants.DEFAULT_IMPLICIT_ITEM_ACCESS;
        }
    }

    @Modified
    public void modified(Map<String, Object> config) {
        processConfig(config);
        notifyListeners();
    }

    @Deactivate
    public void dispose() {
        itemRegistry.removeRegistryChangeListener(itemRegistryChangeListener);
        metadataRegistry.removeRegistryChangeListener(voiceSystemMetadataChangeListener);
        listeners.clear();
    }

    private void notifyListeners() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (Throwable throwable) {
                logger.error("Cannot inform the listener \"{}\": {}", listener, throwable.getMessage(), throwable);
            }
        }
    }

    @Override
    public void addItemAccessChangeListener(Runnable listener) {
        listeners.add(listener);
    }

    @Override
    public void removeItemAccessChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    @Override
    public ItemPermission getPermission(Item item) {
        return getItemPermissionDetails(item).permission();
    }

    @Override
    public boolean isAccessible(Item item) {
        // the group-member rule only turns READ_WRITE into READ_ONLY, so the members don't need to be resolved
        return resolveOwnOrInheritedAccess(item, implicitPermission).permission() != ItemPermission.NO_ACCESS;
    }

    @Override
    public ItemPermissionDetails getItemPermissionDetails(Item item) {
        return new Resolution().getItemPermissionDetails(item);
    }

    @Override
    public List<Item> getAccessibleItems(Collection<Item> items) {
        Resolution resolution = new Resolution();
        return items.stream()
                .filter(item -> resolution.getItemPermissionDetails(item).permission() != ItemPermission.NO_ACCESS)
                .toList();
    }

    /**
     * Resolves permissions from the current Item and metadata state and remembers intermediate results, so that
     * resolving many Items does not walk the same groups over and over again.
     * <p>
     * A resolution must only be used within a single call: the permission depends on the groups of an Item and its
     * ancestors and on the members of a group and its nested groups, which {@link GroupItem#addMember(Item)} changes
     * without a registry event.
     */
    class Resolution {
        private final ItemPermission implicitPermission = ItemPermissionResolverImpl.this.implicitPermission;
        private final Map<Item, ItemPermissionDetails> ownOrInheritedAccess = new IdentityHashMap<>();
        // a remembered null means that the group has no member restriction
        private final Map<Item, @Nullable ItemPermissionDetails> memberRestrictions = new IdentityHashMap<>();

        ItemPermissionDetails getItemPermissionDetails(Item item) {
            ItemPermissionDetails details = getOwnOrInheritedAccess(item);
            if (details.permission() == ItemPermission.READ_WRITE && item instanceof GroupItem groupItem) {
                // a command sent to a group is forwarded to all of its members, so a group must not be writable if any
                // of its (nested) members is not
                ItemPermissionDetails memberRestriction = getMemberRestriction(groupItem);
                if (memberRestriction != null) {
                    return memberRestriction;
                }
            }
            return details;
        }

        private @Nullable ItemPermissionDetails getMemberRestriction(GroupItem groupItem) {
            if (memberRestrictions.containsKey(groupItem)) {
                return memberRestrictions.get(groupItem);
            }
            Set<String> visitedGroups = new HashSet<>();
            visitedGroups.add(groupItem.getName());
            return resolveMemberRestriction(groupItem, visitedGroups).restriction();
        }

        /**
         * Resolves the restriction caused by the first member, depth-first, of the group and its nested groups that is
         * not writable. Nested groups that were already visited are skipped.
         * <p>
         * The result for a group is only remembered if it does not depend on the groups visited before it: a skipped
         * group without a remembered result is still being resolved (circular group membership) or was itself resolved
         * depending on the groups visited before it, so resolving the group on its own could give another result.
         */
        private MemberRestriction resolveMemberRestriction(GroupItem groupItem, Set<String> visitedGroups) {
            boolean dependsOnVisitedGroups = false;
            ItemPermissionDetails restriction = null;
            for (Item member : groupItem.getMembers()) {
                ItemPermissionDetails memberDetails = getOwnOrInheritedAccess(member);
                if (memberDetails.permission() != ItemPermission.READ_WRITE) {
                    restriction = new ItemPermissionDetails(ItemPermission.READ_ONLY, memberDetails.source());
                    break;
                }
                if (member instanceof GroupItem memberGroup) {
                    boolean remembered = memberRestrictions.containsKey(memberGroup);
                    if (!visitedGroups.add(member.getName())) {
                        dependsOnVisitedGroups |= !remembered;
                        continue;
                    }
                    MemberRestriction nested = remembered
                            ? new MemberRestriction(memberRestrictions.get(memberGroup), false)
                            : resolveMemberRestriction(memberGroup, visitedGroups);
                    dependsOnVisitedGroups |= nested.dependsOnVisitedGroups();
                    if (nested.restriction() != null) {
                        restriction = nested.restriction();
                        break;
                    }
                }
            }
            if (!dependsOnVisitedGroups) {
                memberRestrictions.put(groupItem, restriction);
            }
            return new MemberRestriction(restriction, dependsOnVisitedGroups);
        }

        private ItemPermissionDetails getOwnOrInheritedAccess(Item item) {
            ItemPermissionDetails details = ownOrInheritedAccess.get(item);
            if (details == null) {
                details = resolveOwnOrInheritedAccess(item, implicitPermission);
                ownOrInheritedAccess.put(item, details);
            }
            return details;
        }
    }

    private record MemberRestriction(@Nullable ItemPermissionDetails restriction, boolean dependsOnVisitedGroups) {
    }

    private ItemPermissionDetails resolveOwnOrInheritedAccess(Item item, ItemPermission implicitPermission) {
        ItemPermission permission = getPermissionMetadata(item);
        if (permission != null) {
            return new ItemPermissionDetails(permission, item.getName());
        }

        Set<String> visitedGroups = new HashSet<>();
        if (item instanceof GroupItem) {
            visitedGroups.add(item.getName());
        }
        ItemPermissionDetails inherited = resolveInheritedAccess(item, visitedGroups);
        return inherited != null ? inherited : new ItemPermissionDetails(implicitPermission, SYSTEM_DEFAULT_SOURCE);
    }

    private @Nullable ItemPermissionDetails resolveInheritedAccess(Item item, Set<String> visitedGroups) {
        Set<String> currentLayer = new HashSet<>();
        for (String groupName : item.getGroupNames()) {
            if (visitedGroups.add(groupName)) {
                currentLayer.add(groupName);
            }
        }

        while (!currentLayer.isEmpty()) {
            ItemPermissionDetails layerPermission = null;
            Set<String> nextLayer = new HashSet<>();

            for (String groupName : currentLayer) {
                Item group = itemRegistry.get(groupName);
                if (group == null) {
                    continue;
                }
                ItemPermission permission = getPermissionMetadata(group);
                if (permission != null) {
                    if (permission == ItemPermission.NO_ACCESS) {
                        return new ItemPermissionDetails(ItemPermission.NO_ACCESS, groupName); // NO_ACCESS has priority
                                                                                               // in same layer
                    }
                    if (layerPermission == null || permission.ordinal() < layerPermission.permission().ordinal()) {
                        layerPermission = new ItemPermissionDetails(permission, groupName);
                    }
                }
                for (String parentGroupName : group.getGroupNames()) {
                    if (visitedGroups.add(parentGroupName)) {
                        nextLayer.add(parentGroupName);
                    }
                }
            }

            if (layerPermission != null) {
                return layerPermission;
            }
            currentLayer = nextLayer;
        }

        return null;
    }

    private @Nullable ItemPermission getPermissionMetadata(Item item) {
        Metadata metadata = metadataRegistry.get(new MetadataKey(VOICE_SYSTEM_NAMESPACE, item.getName()));
        if (metadata != null) {
            Object permissionValue = metadata.getConfiguration().get(PERMISSION_PROPERTY);
            if (permissionValue instanceof String s) {
                try {
                    return ItemPermission.valueOf(s);
                } catch (IllegalArgumentException e) {
                    logger.warn(
                            "Invalid value '{}' for 'permission' configuration of 'voiceSystem' metadata of item '{}'.",
                            s, item.getName());
                }
            }
        }
        return null;
    }
}

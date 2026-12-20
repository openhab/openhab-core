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
package org.openhab.core.thing.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Method;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.common.SafeCaller;
import org.openhab.core.common.SafeCallerBuilder;
import org.openhab.core.config.core.ConfigDescriptionRegistry;
import org.openhab.core.config.core.validation.ConfigDescriptionValidator;
import org.openhab.core.config.core.validation.ConfigValidationException;
import org.openhab.core.config.core.validation.ConfigValidationMessage;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.service.ReadyService;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.openhab.core.test.java.JavaTest;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.thing.binding.ThingHandlerCallback;
import org.openhab.core.thing.binding.ThingHandlerFactory;
import org.openhab.core.thing.binding.builder.ThingBuilder;
import org.openhab.core.thing.i18n.ThingStatusInfoI18nLocalizationService;
import org.openhab.core.thing.internal.ThingTracker.ThingTrackerEvent;
import org.openhab.core.thing.internal.update.ThingUpdateInstructionReader;
import org.openhab.core.thing.link.ItemChannelLinkRegistry;
import org.openhab.core.thing.type.ChannelGroupTypeRegistry;
import org.openhab.core.thing.type.ChannelTypeRegistry;
import org.openhab.core.thing.type.ThingType;
import org.openhab.core.thing.type.ThingTypeRegistry;
import org.openhab.core.util.BundleResolver;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;

/**
 * @author Simon Kaufmann - Initial contribution
 * @author Arne Seime - Tests for status updates from disposed handlers
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ThingManagerImplTest extends JavaTest {

    private @Mock @NonNullByDefault({}) ChannelGroupTypeRegistry channelGroupTypeRegistryMock;
    private @Mock @NonNullByDefault({}) ChannelTypeRegistry channelTypeRegistryMock;
    private @Mock @NonNullByDefault({}) CommunicationManager communicationManagerMock;
    private @Mock @NonNullByDefault({}) EventPublisher eventPublisherMock;
    private @Mock @NonNullByDefault({}) ConfigDescriptionRegistry configDescriptionRegistryMock;
    private @Mock @NonNullByDefault({}) ConfigDescriptionValidator configDescriptionValidatorMock;
    private @Mock @NonNullByDefault({}) ItemChannelLinkRegistry itemChannelLinkRegistryMock;
    private @Mock @NonNullByDefault({}) ThingTypeRegistry thingTypeRegistryMock;
    private @Mock @NonNullByDefault({}) ReadyService readyServiceMock;
    private @Mock @NonNullByDefault({}) SafeCaller safeCallerMock;
    private @Mock @NonNullByDefault({}) Storage<Object> storageMock;
    private @Mock @NonNullByDefault({}) StorageService storageServiceMock;
    private @Mock @NonNullByDefault({}) Thing thingMock;
    private @Mock @NonNullByDefault({}) ThingRegistryImpl thingRegistryMock;
    private @Mock @NonNullByDefault({}) BundleResolver bundleResolverMock;
    private @Mock @NonNullByDefault({}) ThingUpdateInstructionReader thingUpdateInstructionReaderMock;
    private @Mock @NonNullByDefault({}) TranslationProvider translationProviderMock;
    private @Mock @NonNullByDefault({}) BundleContext bundleContextMock;
    private @Mock @NonNullByDefault({}) ThingType thingTypeMock;

    // This class is final so it cannot be mocked
    private final ThingStatusInfoI18nLocalizationService thingStatusInfoI18nLocalizationService = new ThingStatusInfoI18nLocalizationService();

    @BeforeEach
    public void setup() {
        when(thingMock.getUID()).thenReturn(new ThingUID("test", "thing"));
        when(thingMock.getStatusInfo())
                .thenReturn(new ThingStatusInfo(ThingStatus.UNINITIALIZED, ThingStatusDetail.NONE, null));
        when(thingTypeMock.getConfigDescriptionURI()).thenReturn(null);
        when(thingTypeRegistryMock.getThingType(any())).thenReturn(thingTypeMock);
    }

    private ThingManagerImpl createThingManager() {
        return new ThingManagerImpl(channelGroupTypeRegistryMock, channelTypeRegistryMock, communicationManagerMock,
                configDescriptionRegistryMock, configDescriptionValidatorMock, eventPublisherMock,
                itemChannelLinkRegistryMock, readyServiceMock, safeCallerMock, storageServiceMock, thingRegistryMock,
                thingStatusInfoI18nLocalizationService, thingTypeRegistryMock, thingUpdateInstructionReaderMock,
                bundleResolverMock, translationProviderMock, bundleContextMock);
    }

    private static NoClassDefFoundError missingFactoryDependency() {
        NoClassDefFoundError error = new NoClassDefFoundError("javax/activation/CommandMap");
        error.setStackTrace(new StackTraceElement[0]);
        return error;
    }

    @SuppressWarnings("unchecked")
    private void stubSuccessfulInitialization(Thing thing, ThingHandler handler) {
        SafeCallerBuilder<ThingHandler> safeCallerBuilderMock = mock(SafeCallerBuilder.class);
        when(safeCallerBuilderMock.onTimeout(any())).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.onException(any())).thenReturn(safeCallerBuilderMock);
        when(safeCallerBuilderMock.build()).thenReturn(handler);
        when(safeCallerMock.create(eq(handler), eq(ThingHandler.class))).thenReturn(safeCallerBuilderMock);
        when(handler.getThing()).thenReturn(thing);
        when(thing.getHandler()).thenReturn(handler);
        when(thingTypeMock.getSupportedBridgeTypeUIDs()).thenReturn(List.of());
    }

    @Test
    public void thingHandlerFactoryLifecycle() {
        ThingHandlerFactory mockFactory1 = mock(ThingHandlerFactory.class);
        ThingHandlerFactory mockFactory2 = mock(ThingHandlerFactory.class);
        when(storageServiceMock.getStorage(any(), any())).thenReturn(storageMock);
        when(storageMock.get(any())).thenReturn(null);

        ThingManagerImpl thingManager = createThingManager();

        thingManager.thingAdded(thingMock, ThingTrackerEvent.THING_ADDED);

        thingManager.addThingHandlerFactory(mockFactory1);
        verify(mockFactory1, atLeastOnce()).supportsThingType(any());
        thingManager.removeThingHandlerFactory(mockFactory1);

        thingManager.addThingHandlerFactory(mockFactory2);
        verify(mockFactory2, atLeastOnce()).supportsThingType(any());
        thingManager.removeThingHandlerFactory(mockFactory2);
    }

    @Test
    public void setEnabledWithUnknownThingUID() throws Exception {
        ThingUID unknownUID = new ThingUID("someBundle", "someType", "someID");

        when(storageServiceMock.getStorage(eq("thing_status_storage"), any(ClassLoader.class))).thenReturn(storageMock);

        ThingManagerImpl thingManager = createThingManager();

        thingManager.setEnabled(unknownUID, true);
        verify(storageMock).remove(eq(unknownUID.getAsString()));

        thingManager.setEnabled(unknownUID, false);
        verify(storageMock).put(eq(unknownUID.getAsString()), eq(""));
    }

    @Test
    public void isEnabledWithUnknownThingUIDAndNullStorage() throws Exception {
        ThingUID unknownUID = new ThingUID("someBundle", "someType", "someID");

        when(storageServiceMock.getStorage(eq("thing_status_storage"), any(ClassLoader.class))).thenReturn(storageMock);

        ThingManagerImpl thingManager = createThingManager();

        assertTrue(thingManager.isEnabled(unknownUID));
    }

    @Test
    public void isEnabledWithUnknownThingUIDAndNonNullStorage() throws Exception {
        ThingUID unknownUID = new ThingUID("someBundle", "someType", "someID");

        when(storageMock.containsKey(unknownUID.getAsString())).thenReturn(false);
        when(storageServiceMock.getStorage(eq("thing_status_storage"), any(ClassLoader.class))).thenReturn(storageMock);

        ThingManagerImpl thingManager = createThingManager();

        assertTrue(thingManager.isEnabled(unknownUID));

        when(storageMock.containsKey(unknownUID.getAsString())).thenReturn(true);
        when(storageServiceMock.getStorage(eq("thing_status_storage"), any(ClassLoader.class))).thenReturn(storageMock);

        assertFalse(thingManager.isEnabled(unknownUID));
    }

    @Test
    public void removingNonExistingThingLogsError() {
        setupInterceptedLogger(ThingManagerImpl.class, LogLevel.DEBUG);

        ThingManagerImpl thingManager = createThingManager();

        thingManager.thingRemoved(thingMock, ThingTrackerEvent.THING_REMOVED);

        stopInterceptedLogger(ThingManagerImpl.class);
        assertLogMessage(ThingManagerImpl.class, LogLevel.ERROR,
                "Trying to remove thing 'test::thing', but is not tracked by ThingManager. This is a bug.");
    }

    @Test
    public void addingExistingThingLogsError() {
        when(storageServiceMock.getStorage(any(), any())).thenReturn(storageMock);
        when(storageMock.get(any())).thenReturn(null);

        setupInterceptedLogger(ThingManagerImpl.class, LogLevel.DEBUG);

        ThingManagerImpl thingManager = createThingManager();

        thingManager.thingAdded(thingMock, ThingTrackerEvent.THING_ADDED);
        thingManager.thingAdded(thingMock, ThingTrackerEvent.THING_ADDED);

        stopInterceptedLogger(ThingManagerImpl.class);
        assertLogMessage(ThingManagerImpl.class, LogLevel.ERROR,
                "A thing with UID 'test::thing' is already tracked by ThingManager. This is a bug.");
    }

    @Test
    public void handlerFactoryThrowingErrorDoesNotPropagate() {
        when(storageServiceMock.getStorage(any(), any())).thenReturn(storageMock);
        when(storageMock.get(any())).thenReturn(null);

        ThingManagerImpl thingManager = createThingManager();

        ThingHandlerFactory brokenFactory = mock(ThingHandlerFactory.class);
        when(brokenFactory.supportsThingType(any())).thenReturn(true);
        when(brokenFactory.registerHandler(any())).thenAnswer(invocation -> {
            throw missingFactoryDependency();
        });

        thingManager.addThingHandlerFactory(brokenFactory);
        assertDoesNotThrow(() -> thingManager.thingAdded(thingMock, ThingTrackerEvent.THING_ADDED));

        verify(brokenFactory, atLeastOnce()).registerHandler(any());
        // the failure must be isolated to the thing's status instead of escaping
        ArgumentCaptor<ThingStatusInfo> statusInfoCaptor = ArgumentCaptor.forClass(ThingStatusInfo.class);
        verify(thingMock, atLeastOnce()).setStatusInfo(statusInfoCaptor.capture());
        assertEquals(ThingStatusDetail.HANDLER_REGISTERING_ERROR, statusInfoCaptor.getValue().getStatusDetail());
    }

    @Test
    public void factoryWithThrowingSupportsThingTypeIsSkipped() {
        when(storageServiceMock.getStorage(any(), any())).thenReturn(storageMock);
        when(storageMock.get(any())).thenReturn(null);

        ThingManagerImpl thingManager = createThingManager();

        ThingHandlerFactory brokenFactory = mock(ThingHandlerFactory.class);
        when(brokenFactory.supportsThingType(any())).thenAnswer(invocation -> {
            throw missingFactoryDependency();
        });

        ThingHandlerFactory goodFactory = mock(ThingHandlerFactory.class);
        when(goodFactory.supportsThingType(any())).thenReturn(true);
        ThingHandler handlerMock = mock(ThingHandler.class);
        when(goodFactory.registerHandler(any())).thenReturn(handlerMock);
        stubSuccessfulInitialization(thingMock, handlerMock);

        thingManager.addThingHandlerFactory(brokenFactory);
        thingManager.addThingHandlerFactory(goodFactory);

        assertDoesNotThrow(() -> thingManager.thingAdded(thingMock, ThingTrackerEvent.THING_ADDED));
        verify(goodFactory, atLeastOnce()).registerHandler(any());
    }

    @Test
    public void addThingHandlerFactoryContinuesAfterError() {
        when(storageServiceMock.getStorage(any(), any())).thenReturn(storageMock);
        when(storageMock.get(any())).thenReturn(null);

        ThingManagerImpl thingManager = createThingManager();

        Thing thing2 = mock(Thing.class);
        when(thing2.getUID()).thenReturn(new ThingUID("test", "thing2"));
        when(thing2.getStatusInfo())
                .thenReturn(new ThingStatusInfo(ThingStatus.UNINITIALIZED, ThingStatusDetail.NONE, null));

        ThingHandlerFactory factory = mock(ThingHandlerFactory.class);
        when(factory.supportsThingType(any())).thenReturn(true);
        ThingHandler handlerMock = mock(ThingHandler.class);
        when(factory.registerHandler(any())).thenAnswer(invocation -> {
            Thing thing = invocation.getArgument(0);
            if (thing.getUID().equals(thing2.getUID())) {
                return handlerMock;
            }
            throw missingFactoryDependency();
        });
        stubSuccessfulInitialization(thing2, handlerMock);

        thingManager.thingAdded(thingMock, ThingTrackerEvent.THING_ADDED);
        thingManager.thingAdded(thing2, ThingTrackerEvent.THING_ADDED);

        assertDoesNotThrow(() -> thingManager.addThingHandlerFactory(factory));
        // both things were processed although the registration of the first one failed with an Error
        verify(factory, atLeastOnce()).registerHandler(thingMock);
        verify(factory, atLeastOnce()).registerHandler(thing2);
    }

    @Test
    public void prerequisiteCheckSurvivesErrorFromBrokenHandlerFactory() throws Exception {
        when(storageServiceMock.getStorage(any(), any())).thenReturn(storageMock);
        when(storageMock.get(any())).thenReturn(null);

        ThingTypeUID brokenTypeUID = new ThingTypeUID("test", "broken");
        ThingTypeUID goodTypeUID = new ThingTypeUID("test", "good");
        when(thingMock.getThingTypeUID()).thenReturn(brokenTypeUID);

        // initially the thing types are not in the registry, so both things are not ready
        when(thingTypeRegistryMock.getThingType(any())).thenReturn(null);

        ThingManagerImpl thingManager = createThingManager();

        ThingHandlerFactory brokenFactory = mock(ThingHandlerFactory.class);
        when(brokenFactory.supportsThingType(eq(brokenTypeUID))).thenReturn(true);
        when(brokenFactory.registerHandler(any())).thenAnswer(invocation -> {
            throw missingFactoryDependency();
        });

        Thing thing2 = mock(Thing.class);
        when(thing2.getUID()).thenReturn(new ThingUID("test", "thing2"));
        when(thing2.getThingTypeUID()).thenReturn(goodTypeUID);
        when(thing2.getStatusInfo())
                .thenReturn(new ThingStatusInfo(ThingStatus.UNINITIALIZED, ThingStatusDetail.NONE, null));

        ThingHandlerFactory goodFactory = mock(ThingHandlerFactory.class);
        when(goodFactory.supportsThingType(eq(goodTypeUID))).thenReturn(true);
        ThingHandler handlerMock = mock(ThingHandler.class);
        when(goodFactory.registerHandler(any())).thenReturn(handlerMock);
        stubSuccessfulInitialization(thing2, handlerMock);

        thingManager.thingAdded(thingMock, ThingTrackerEvent.THING_ADDED);
        thingManager.thingAdded(thing2, ThingTrackerEvent.THING_ADDED);
        thingManager.addThingHandlerFactory(brokenFactory);
        thingManager.addThingHandlerFactory(goodFactory);

        // now the thing types arrive, so both things become ready
        when(thingTypeRegistryMock.getThingType(any())).thenReturn(thingTypeMock);

        Method checkMethod = ThingManagerImpl.class.getDeclaredMethod("checkMissingPrerequisites");
        checkMethod.setAccessible(true);
        // an escaping Error here would cancel the periodically executed prerequisite check permanently
        checkMethod.invoke(thingManager);

        verify(brokenFactory, atLeastOnce()).registerHandler(thingMock);
        // the thing with the good factory was still processed although the broken one failed first
        verify(goodFactory, atLeastOnce()).registerHandler(thing2);
    }

    @Test
    public void statusUpdatesFromHandlerBeingDisposedAreIgnored() {
        Thing thing = ThingBuilder.create(new ThingTypeUID("test", "type"), "disposed").build();
        ThingHandler handler = mock(ThingHandler.class);
        ThingHandlerFactory factory = createFactoryFor(thing, handler);
        ThingManagerImpl thingManager = createThingManager();
        thingManager.thingAdded(thing, ThingTrackerEvent.THING_ADDED);
        thingManager.addThingHandlerFactory(factory);
        ThingHandlerCallback callback = captureCallback(handler, 1);
        callback.statusUpdated(thing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));
        assertEquals(ThingStatus.ONLINE, thing.getStatus());

        // the handler's own threads keep reporting while the framework disposes it
        List<ThingStatusInfo> statusDuringDispose = new ArrayList<>();
        doAnswer(invocation -> {
            callback.statusUpdated(thing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));
            statusDuringDispose.add(thing.getStatusInfo());
            return null;
        }).when(handler).dispose();

        thingManager.removeThingHandlerFactory(factory);
        callback.statusUpdated(thing,
                new ThingStatusInfo(ThingStatus.OFFLINE, ThingStatusDetail.COMMUNICATION_ERROR, null));

        assertEquals(List.of(new ThingStatusInfo(ThingStatus.UNINITIALIZED, ThingStatusDetail.NONE, null)),
                statusDuringDispose);
        assertEquals(new ThingStatusInfo(ThingStatus.UNINITIALIZED, ThingStatusDetail.HANDLER_MISSING_ERROR, null),
                thing.getStatusInfo());
    }

    @Test
    public void statusUpdatesAreAcceptedAgainAfterHandlerIsInitializedAgain() {
        Thing thing = ThingBuilder.create(new ThingTypeUID("test", "type"), "reinitialized").build();
        ThingHandler handler = mock(ThingHandler.class);
        ThingHandlerFactory factory = createFactoryFor(thing, handler);
        ThingManagerImpl thingManager = createThingManager();
        thingManager.thingAdded(thing, ThingTrackerEvent.THING_ADDED);
        thingManager.addThingHandlerFactory(factory);
        thingManager.removeThingHandlerFactory(factory);

        thingManager.addThingHandlerFactory(factory);
        assertEquals(ThingStatus.INITIALIZING, thing.getStatus());
        captureCallback(handler, 2).statusUpdated(thing,
                new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));

        assertEquals(ThingStatus.ONLINE, thing.getStatus());
    }

    @Test
    public void statusUpdatesFromHandlerOfDisabledThingAreIgnored() {
        Thing thing = ThingBuilder.create(new ThingTypeUID("test", "type"), "disabled").build();
        ThingHandler handler = mock(ThingHandler.class);
        ThingHandlerFactory factory = createFactoryFor(thing, handler);
        ThingManagerImpl thingManager = createThingManager();
        thingManager.thingAdded(thing, ThingTrackerEvent.THING_ADDED);
        thingManager.addThingHandlerFactory(factory);
        ThingHandlerCallback callback = captureCallback(handler, 1);
        callback.statusUpdated(thing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));
        doAnswer(invocation -> {
            callback.statusUpdated(thing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));
            return null;
        }).when(handler).dispose();
        when(storageMock.containsKey(thing.getUID().getAsString())).thenReturn(true);

        thingManager.setEnabled(thing.getUID(), false);
        callback.statusUpdated(thing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));

        assertEquals(new ThingStatusInfo(ThingStatus.UNINITIALIZED, ThingStatusDetail.DISABLED, null),
                thing.getStatusInfo());
    }

    @Test
    public void statusUpdatesAreIgnoredWhileUpdatedConfigurationIsInvalid() throws Exception {
        Thing thing = ThingBuilder.create(new ThingTypeUID("test", "type"), "invalid").build();
        ThingHandler handler = mock(ThingHandler.class);
        ThingHandlerFactory factory = createFactoryFor(thing, handler);
        ThingManagerImpl thingManager = createThingManager();
        thingManager.thingAdded(thing, ThingTrackerEvent.THING_ADDED);
        thingManager.addThingHandlerFactory(factory);
        ThingHandlerCallback callback = captureCallback(handler, 1);
        callback.statusUpdated(thing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));

        // the updated configuration is invalid: the handler is disposed but stays registered
        when(thingTypeMock.getConfigDescriptionURI()).thenReturn(new URI("test:type"));
        Bundle bundle = mock(Bundle.class);
        when(bundleContextMock.getBundle()).thenReturn(bundle);
        doThrow(new ConfigValidationException(bundle, translationProviderMock,
                List.of(new ConfigValidationMessage("param", "invalid", "invalid"))))
                .when(configDescriptionValidatorMock).validate(any(), any());
        Thing updatedThing = ThingBuilder.create(thing.getThingTypeUID(), thing.getUID()).build();
        updatedThing.setStatusInfo(thing.getStatusInfo());
        doAnswer(invocation -> {
            callback.statusUpdated(thing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));
            return null;
        }).when(handler).dispose();
        thingManager.thingUpdated(thing, updatedThing, ThingTrackerEvent.THING_UPDATED);
        callback.statusUpdated(updatedThing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));

        assertEquals(ThingStatusDetail.HANDLER_CONFIGURATION_PENDING, updatedThing.getStatusInfo().getStatusDetail());

        // once the configuration is valid again, the same handler is initialized and may report again
        doNothing().when(configDescriptionValidatorMock).validate(any(), any());
        callback.configurationUpdated(updatedThing);
        assertEquals(ThingStatus.INITIALIZING, updatedThing.getStatus());
        callback.statusUpdated(updatedThing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));

        assertEquals(ThingStatus.ONLINE, updatedThing.getStatus());
    }

    @Test
    public void removalCanCompleteWhileUpdatedConfigurationIsInvalid() throws Exception {
        Thing thing = ThingBuilder.create(new ThingTypeUID("test", "type"), "invalidremove").build();
        ThingHandler handler = mock(ThingHandler.class);
        ThingHandlerFactory factory = createFactoryFor(thing, handler);
        ThingManagerImpl thingManager = createThingManager();
        thingManager.thingAdded(thing, ThingTrackerEvent.THING_ADDED);
        thingManager.addThingHandlerFactory(factory);
        ThingHandlerCallback callback = captureCallback(handler, 1);
        callback.statusUpdated(thing, new ThingStatusInfo(ThingStatus.ONLINE, ThingStatusDetail.NONE, null));

        // the updated configuration is invalid: the handler is disposed but stays registered
        when(thingTypeMock.getConfigDescriptionURI()).thenReturn(new URI("test:type"));
        Bundle bundle = mock(Bundle.class);
        when(bundleContextMock.getBundle()).thenReturn(bundle);
        doThrow(new ConfigValidationException(bundle, translationProviderMock,
                List.of(new ConfigValidationMessage("param", "invalid", "invalid"))))
                .when(configDescriptionValidatorMock).validate(any(), any());
        Thing updatedThing = ThingBuilder.create(thing.getThingTypeUID(), thing.getUID()).build();
        updatedThing.setStatusInfo(thing.getStatusInfo());
        thingManager.thingUpdated(thing, updatedThing, ThingTrackerEvent.THING_UPDATED);
        assertSame(handler, updatedThing.getHandler());

        // the thing is removed and the retained handler, which still holds the original thing, acknowledges it
        thingManager.thingRemoving(updatedThing, ThingTrackerEvent.THING_REMOVING);
        callback.statusUpdated(handler.getThing(),
                new ThingStatusInfo(ThingStatus.REMOVED, ThingStatusDetail.NONE, null));

        assertEquals(ThingStatus.REMOVED, updatedThing.getStatus());
        verify(thingRegistryMock, timeout(5000)).forceRemove(thing.getUID());
    }

    @Test
    public void removalCanCompleteWhenHandlerIsInitializedAgainInRemovingStatus() {
        Thing thing = ThingBuilder.create(new ThingTypeUID("test", "type"), "removing").build();
        ThingHandler handler = mock(ThingHandler.class);
        ThingHandlerFactory factory = createFactoryFor(thing, handler);
        ThingManagerImpl thingManager = createThingManager();
        thingManager.thingAdded(thing, ThingTrackerEvent.THING_ADDED);
        thingManager.addThingHandlerFactory(factory);
        thingManager.removeThingHandlerFactory(factory);
        thingManager.thingRemoving(thing, ThingTrackerEvent.THING_REMOVING);

        thingManager.addThingHandlerFactory(factory);
        assertEquals(ThingStatus.REMOVING, thing.getStatus());
        captureCallback(handler, 2).statusUpdated(thing,
                new ThingStatusInfo(ThingStatus.REMOVED, ThingStatusDetail.NONE, null));

        assertEquals(ThingStatus.REMOVED, thing.getStatus());
    }

    @SuppressWarnings("unchecked")
    private ThingHandlerFactory createFactoryFor(Thing thing, ThingHandler handler) {
        when(storageServiceMock.getStorage(any(), any())).thenReturn(storageMock);
        when(thingTypeMock.getSupportedBridgeTypeUIDs()).thenReturn(List.of());
        ThingHandlerFactory factory = mock(ThingHandlerFactory.class);
        when(factory.supportsThingType(thing.getThingTypeUID())).thenReturn(true);
        when(factory.registerHandler(thing)).thenReturn(handler);
        when(handler.getThing()).thenReturn(thing);

        SafeCallerBuilder<ThingHandler> handlerCallerBuilder = mock(SafeCallerBuilder.class);
        when(handlerCallerBuilder.onTimeout(any())).thenReturn(handlerCallerBuilder);
        when(handlerCallerBuilder.onException(any())).thenReturn(handlerCallerBuilder);
        when(handlerCallerBuilder.build()).thenReturn(handler);
        when(safeCallerMock.create(eq(handler), eq(ThingHandler.class))).thenReturn(handlerCallerBuilder);
        when(safeCallerMock.create(any(Runnable.class), eq(Runnable.class))).thenAnswer(invocation -> {
            SafeCallerBuilder<Runnable> runnableCallerBuilder = mock(SafeCallerBuilder.class);
            when(runnableCallerBuilder.build()).thenReturn(invocation.getArgument(0));
            return runnableCallerBuilder;
        });
        return factory;
    }

    private ThingHandlerCallback captureCallback(ThingHandler handler, int registrations) {
        ArgumentCaptor<ThingHandlerCallback> callbackCaptor = ArgumentCaptor.forClass(ThingHandlerCallback.class);
        verify(handler, atLeast(registrations)).setCallback(callbackCaptor.capture());
        return callbackCaptor.getAllValues().stream().filter(Objects::nonNull).reduce((first, second) -> second)
                .orElseThrow();
    }

    @Test
    public void replacingThingWithWrongUIDLogsError() {
        when(storageServiceMock.getStorage(any(), any())).thenReturn(storageMock);
        when(storageMock.get(any())).thenReturn(null);

        Thing thingMock2 = mock(Thing.class);

        when(thingMock2.getUID()).thenReturn(new ThingUID("test", "thing2"));
        when(thingMock2.getStatusInfo())
                .thenReturn(new ThingStatusInfo(ThingStatus.UNINITIALIZED, ThingStatusDetail.NONE, null));

        setupInterceptedLogger(ThingManagerImpl.class, LogLevel.DEBUG);

        ThingManagerImpl thingManager = createThingManager();

        thingManager.thingAdded(thingMock, ThingTrackerEvent.THING_ADDED);
        thingManager.thingUpdated(thingMock2, thingMock, ThingTrackerEvent.THING_ADDED);

        stopInterceptedLogger(ThingManagerImpl.class);
        assertLogMessage(ThingManagerImpl.class, LogLevel.ERROR,
                "Thing 'test::thing2' is different from thing tracked by ThingManager. This is a bug.");
    }
}

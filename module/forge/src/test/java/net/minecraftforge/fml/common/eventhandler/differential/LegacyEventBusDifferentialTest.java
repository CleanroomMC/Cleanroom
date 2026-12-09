package net.minecraftforge.fml.common.eventhandler.differential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.List;

import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import net.minecraftforge.fml.common.eventhandler.differential.fixtures.LegacyDispatchScenarios;
import net.minecraftforge.fml.common.eventhandler.differential.fixtures.LegacyMetadataScenarios;
import net.minecraftforge.fml.common.eventhandler.differential.fixtures.LegacySubscriberScenarios;
import net.minecraftforge.fml.common.eventhandler.differential.fixtures.inherited.PackageParent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyEventBusDifferentialTest {
    private static HistoricalEventBusFixture historical;

    @BeforeAll
    static void compileHistory(@TempDir Path output) throws Exception {
        if (ForgeLifecycle.current() == null) {
            new ForgeLifecycle(null, _ -> { });
        }
        HistoricalEventBusFixture.compile(output);
        historical = new HistoricalEventBusFixture(output);
    }

    @AfterAll
    static void closeHistory() throws Exception {
        if (historical != null) {
            historical.close();
        }
    }

    @Test
    void realHistoricalTransformersChangeLoadedClasses() throws Exception {
        var event = LegacyMetadataScenarios.ParameterizedEvent.class;
        assertThatThrownBy(event::getConstructor).isInstanceOf(NoSuchMethodException.class);
        var oldEvent = historical.loadClass(event.getName());
        assertThat(oldEvent.getClassLoader()).isSameAs(historical);
        assertThat(oldEvent.getConstructor().getModifiers()).matches(Modifier::isPublic);

        var parameter = LegacySubscriberScenarios.CallbackEvent.class;
        assertThat(PackageParent.class.getDeclaredMethod("on", parameter).getModifiers()).matches(modifiers -> !Modifier.isPublic(modifiers));
        var oldParent = historical.loadClass(PackageParent.class.getName());
        var oldParameter = historical.loadClass(parameter.getName());
        assertThat(oldParent.getDeclaredMethod("on", oldParameter).getModifiers()).matches(Modifier::isPublic);
    }

    @Test
    void inheritedAnnotationsOnSyntheticAndBuiltinEvents() throws Throwable {
        exact(LegacyMetadataScenarios.class, "inheritedAnnotations", "cancelable=true", "result=true", "value=DENY", "post=true");
        exact(LegacyMetadataScenarios.class, "builtinAnnotations", "pre=true", "post cancelable=false",
            "config has result=true", "config result=ALLOW");
        exact(LegacyMetadataScenarios.class, "abstractChild", "cancelable=true", "has result=true", "post=true");
        exact(LegacyMetadataScenarios.class, "inheritedHandwrittenPropertyConflict", "cancelable=true", "has result=true");
    }

    @Test
    void normalSuperCallsAndSameClassOverride() throws Throwable {
        exact(LegacyMetadataScenarios.class, "superChain", "second cancelable", "first cancelable", "cancelable=true",
            "second result", "first result", "has result=true", "same-class=false/false");
    }

    @Test
    void handwrittenListIdentityAndPerInstanceRouting() throws Throwable {
        exact(LegacyMetadataScenarios.class, "handwrittenListChain", "distinct=true", "shared=true",
            "registered=HIGH", "leaf", "first", "parent", "unregister", "leaf", "first", "parent");
        exact(LegacyMetadataScenarios.class, "instanceLists", "distinct=true", "registered", "other");
    }

    @Test
    void priorityThreadAffinityAndPublicListInvalidation() throws Throwable {
        exact(LegacyDispatchScenarios.class, "priorityAndInheritance", "high:HIGH", "child1:NORMAL",
            "child2:NORMAL", "parent:NORMAL", "same thread=true");
        exact(LegacyDispatchScenarios.class, "publicListInvalidation", "registered", "shared:HIGH", "shared:NORMAL",
            "other bus", "direct unregister", "shared:HIGH", "global unregister");
    }

    @Test
    void dynamicCancellationAndGenericIdentity() throws Throwable {
        exact(LegacyDispatchScenarios.class, "dynamicCancellation", "phase=HIGHEST", "cancelable=true", "canceled=false",
            "cancel", "cancelable=true", "phase=HIGH", "cancelable=true", "canceled=true", "phase=NORMAL",
            "cancelable=true", "canceled=true", "resume", "cancelable=true", "phase=LOW", "cancelable=false",
            "base callback=LOW", "cancelable=false", "post=false");
        exact(LegacyDispatchScenarios.class, "overriddenCanceledGetter", "get canceled", "get canceled", "receive",
            "get canceled", "post=true");
        exact(LegacyDispatchScenarios.class, "genericIdentityAndShortCircuit", "change=HIGH", "selector=java.lang.String",
            "typed=LOW", "matched=false", "change=HIGH", "selector=java.lang.Double", "mismatched=false",
            "change=HIGH", "canceled=true/LOW", "equal distinct selector=true", "selector=java.util.List<java.lang.String>",
            "equal selector post=false");
    }

    @Test
    void dispatchReturnAndExceptionBoundary() throws Throwable {
        exact(LegacyDispatchScenarios.class, "emptyAndShutdown", "cancelable=true", "canceled=true", "empty=true",
            "result without annotation=ALLOW", "shutdown=false");
        exact(LegacyDispatchScenarios.class, "getterExceptions", "getter thrown by identity=true",
            "null getter=NullPointerException");
        exact(LegacyDispatchScenarios.class, "dispatchExceptions", "index=0 cause=IllegalStateException",
            "identities=true/true/true", "phase thrown by identity=true", "index=1 cause=IOException",
            "identities=true/true/true", "wrapped checked=true");
    }

    @Test
    void snapshotAliasingAndReentrantRegistration() throws Throwable {
        exact(LegacyDispatchScenarios.class, "nestedRegistration", "outer", "nested", "new", "resume", "old");
        exact(LegacyDispatchScenarios.class, "mutableArray", "first:HIGH", "replacement:HIGH", "last:LOW", "first:HIGH",
            "handler index=2 cause=NullPointerException", "same bus=true same array=true", "same thrown=true");
        exact(LegacyDispatchScenarios.class, "equalRegistrationKeys", "distinct equal=true", "first", "unregistered equal");
    }

    @Test
    void subscriptionSelectionAndInvocation() throws Throwable {
        exact(LegacySubscriberScenarios.class, "staticAndInstance", "static hidden", "derived static", "static base",
            "base static", "instance", "base instance");
        exact(LegacySubscriberScenarios.class, "inheritedAnnotation", "child:HIGH");
        exact(LegacySubscriberScenarios.class, "publicizedDispatchTarget", "cross-package child:HIGH");
        exact(LegacySubscriberScenarios.class, "subscriberAccess", "package:HIGH", "protected:NORMAL");
        exact(LegacySubscriberScenarios.class, "defaultsAndDiamond", "default:HIGH", "interface annotation:NORMAL");
        exact(LegacySubscriberScenarios.class, "objectParameter", "object callback", "same event=true");
        exact(LegacySubscriberScenarios.class, "receiverBinding", "first", "second", "second");
    }

    @Test
    void contextSetterAndOwnerRestoration() throws Throwable {
        exact(LegacySubscriberScenarios.class, "ownerContext", "context set=true", "listener owner=true",
            "event owner=true", "restored=true");
    }

    @Test
    void definedChangesInRegistrationDoNotCountAsExact() throws Throwable {
        assertThat(old(LegacyMetadataScenarios.class, "constructorProbe")).isEqualTo(List.of("constructed=1"));
        assertThat(LegacyMetadataScenarios.constructorProbe()).isEqualTo(List.of("constructed=0"));
        assertThat(old(LegacyMetadataScenarios.class, "abstractRegistration")).isEqualTo(List.of());
        assertThat(LegacyMetadataScenarios.abstractRegistration()).isEqualTo(List.of("abstract=true"));
        assertThat(old(LegacySubscriberScenarios.class, "covariantBridge")).isEqualTo(List.of("covariant child", "covariant child"));
        assertThat(LegacySubscriberScenarios.covariantBridge()).isEqualTo(List.of("covariant child"));
        assertThatThrownBy(() -> old(LegacySubscriberScenarios.class, "privateSubscriber"))
            .isInstanceOf(RuntimeException.class)
            .hasMessageContaining("Cannot apply @SubscribeEvent to private method");
        assertThat(LegacySubscriberScenarios.privateSubscriber()).isEqualTo(List.of("public"));
    }

    @Test
    void ordinaryEventsWithoutPublicNoArgConstructorStillRegister() throws Throwable {
        exact(LegacyMetadataScenarios.class, "injectedConstructorRegistration", "value=explicit");
    }

    private static void exact(Class<?> scenarios, String scenario, String... expected) throws Throwable {
        Object baseline = old(scenarios, scenario);
        assertThat(baseline).as("%s historical trace", scenario).isEqualTo(List.of(expected));
        assertThat(HistoricalEventBusFixture.run(scenarios.getClassLoader(), scenarios, scenario))
            .as("%s candidate trace", scenario)
            .isEqualTo(baseline);
    }

    private static Object old(Class<?> scenarios, String scenario) throws Throwable {
        return HistoricalEventBusFixture.run(historical, scenarios, scenario);
    }
}

package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

public final class NetflixRuntimeDiscoveryTest {
    private interface BottomTabFixture {
        boolean visible();

        default boolean hasContent() {
            return true;
        }
    }

    private interface AmbiguousBottomTabFixture {
        boolean visible();

        boolean enabled();
    }

    @Test
    public void bottomTabResolverSelectsAbstractVisibilityAndIgnoresDefaultBooleanHelper() {
        Method method = NetflixRuntimeDiscovery.resolveBottomTabVisibilityMethod(
                BottomTabFixture.class);

        assertEquals("visible", method.getName());
        assertEquals(boolean.class, method.getReturnType());
        assertEquals(0, method.getParameterTypes().length);
    }

    @Test
    public void bottomTabResolverRejectsAmbiguousAbstractBooleanContracts() {
        assertNull(NetflixRuntimeDiscovery.resolveBottomTabVisibilityMethod(
                AmbiguousBottomTabFixture.class));
    }

    @Test
    public void listContainerResolverFindsInheritedInterfaceWithElementTypedChildren() {
        assertEquals(SyntheticChildren.class,
                NetflixRuntimeDiscovery.findUniqueListContainerInterface(
                        SyntheticServerElement.class, SyntheticElement.class));
    }

    @Test
    public void listContainerResolverRejectsAmbiguousElementLists() {
        assertNull(NetflixRuntimeDiscovery.findUniqueListContainerInterface(
                AmbiguousSyntheticServerElement.class, SyntheticElement.class));
    }

    @Test
    public void deppRegistryPredicateRequiresElementSetAndFilterResolver() throws Exception {
        Method registryPredicate = SyntheticRegistry.class.getDeclaredMethod(
                "skip", SyntheticElement.class);
        Method unrelatedPredicate = UnrelatedClassifier.class.getDeclaredMethod(
                "skip", SyntheticElement.class);
        Method nonInterfaceResolverPredicate = NoFilterRegistry.class.getDeclaredMethod(
                "skip", SyntheticElement.class);

        assertTrue(NetflixRuntimeDiscovery.hasDeppRegistryPredicateContract(
                registryPredicate, SyntheticElement.class));
        assertFalse(NetflixRuntimeDiscovery.hasDeppRegistryPredicateContract(
                unrelatedPredicate, SyntheticElement.class));
        assertFalse(NetflixRuntimeDiscovery.hasDeppRegistryPredicateContract(
                nonInterfaceResolverPredicate, SyntheticElement.class));
    }

    private abstract static class SyntheticElement { }

    private interface SyntheticFilter { }

    private static final class SyntheticRegistry {
        private final Set<String> elementTypes = new HashSet<>();

        boolean skip(SyntheticElement element) {
            return elementTypes.contains(element.toString());
        }

        SyntheticFilter resolve(SyntheticElement element) {
            return null;
        }
    }

    private static final class UnrelatedClassifier {
        boolean skip(SyntheticElement element) {
            return false;
        }
    }

    private static final class NoFilterRegistry {
        private final Set<String> elementTypes = new HashSet<>();

        boolean skip(SyntheticElement element) {
            return elementTypes.contains(element.toString());
        }

        Object resolve(SyntheticElement element) {
            return null;
        }
    }

    private interface SyntheticChildren {
        List<SyntheticElement> children();
    }

    private interface SyntheticContainer extends SyntheticChildren { }

    private interface SyntheticEvents {
        List<String> events();
    }

    private abstract static class SyntheticServerElement
            implements SyntheticContainer, SyntheticEvents { }

    private interface FirstSyntheticChildren {
        List<SyntheticElement> firstChildren();
    }

    private interface SecondSyntheticChildren {
        List<SyntheticElement> secondChildren();
    }

    private abstract static class AmbiguousSyntheticServerElement
            implements FirstSyntheticChildren, SecondSyntheticChildren { }
}

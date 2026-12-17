package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.lang.reflect.Method;
import java.util.List;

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

    private abstract static class SyntheticElement { }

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

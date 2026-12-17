package dev.projectscarlet.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.lang.reflect.Method;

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
    public void bottomTabResolverRejectsNonInterfaces() {
        assertNull(NetflixRuntimeDiscovery.resolveBottomTabVisibilityMethod(Object.class));
    }
}

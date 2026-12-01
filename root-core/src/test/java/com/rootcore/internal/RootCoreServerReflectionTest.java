package com.rootcore.internal;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Method;

import static org.junit.Assert.assertSame;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class RootCoreServerReflectionTest {

    private interface FirstUnrelated {
        void collide();
    }

    private interface SecondUnrelated {
        void collide();
    }

    @Test
    public void unrelatedInterfaceMethodsKeepTheFirstCandidate() throws Exception {
        Method first = FirstUnrelated.class.getDeclaredMethod("collide");
        Method second = SecondUnrelated.class.getDeclaredMethod("collide");

        Method resolver = RootCoreServer.class.getDeclaredMethod(
                "moreSpecificInterfaceMethod",
                Method.class,
                Method.class
        );
        resolver.setAccessible(true);

        assertSame(first, resolver.invoke(null, first, second));
        assertSame(second, resolver.invoke(null, second, first));
    }
}

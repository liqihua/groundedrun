package io.github.liqihua.groundedrun.access;

import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

/** Stable operation name, independent of the controller method name and all client input. */
@Retention(RUNTIME)
@Target(METHOD)
public @interface ManagementChange {
    String value();
}

package com.ruoyi.web.core.docs;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Explicit publication and Java response binding; never changes runtime authorization. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface CoreApi {
    String value();
    Class<?> response();
    /** Complete internal contracts may be maintained without publishing their route. */
    boolean published() default true;
    /** Documentation only; actual anonymous access must be configured independently in security. */
    boolean anonymous() default false;
    Shape shape() default Shape.DATA;
    String[] queryFields() default {};
    String mediaType() default "application/json";
    /** JSON object consumed by a size-limited stream and validated by its versioned parser. */
    boolean streamedJsonRequest() default false;

    enum Shape { DATA, PAGE, ARRAY, BINARY }
}

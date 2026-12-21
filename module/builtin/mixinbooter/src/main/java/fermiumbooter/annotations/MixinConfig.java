package fermiumbooter.annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Deprecated
public @interface MixinConfig {

    String name();

    boolean classloadEarly() default false;

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    @interface MixinToggle {

        String mixinJson() default "";

        @Deprecated
        String earlyMixin() default "";

        @Deprecated
        String lateMixin() default "";

        boolean defaultValue();

        Condition condition() default Condition.TRUE;

        String toCompare() default "";

    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ ElementType.FIELD, ElementType.TYPE })
    @Repeatable(CompatHandlingContainer.class)
    @interface CompatHandling {

        String modid();

        String modName() default "";

        String targetVersionRange() default "";

        boolean desired();

        boolean disableMixin() default true;

        boolean warnIngame() default true;

        String reason() default "Undefined";

    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ ElementType.FIELD, ElementType.TYPE })
    @interface CompatHandlingContainer {

        CompatHandling[] value();

    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @Repeatable(ConfigToggleContainer.class)
    @interface ConfigToggle {

        String file();

        String category() default "";

        String name();

        boolean defaultEnabled();

        Condition condition() default Condition.TRUE;

        String toCompare() default "";

    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @interface ConfigToggleContainer {

        ConfigToggle[] value();

    }

    enum Condition {

        TRUE,
        FALSE,
        EQUALS,
        NOT_EQUALS,
        GREATER,
        GREATER_OR_EQUAL,
        LESS,
        LESS_OR_EQUAL,
        EMPTY,
        NOT_EMPTY,
        CONTAINS

    }

}

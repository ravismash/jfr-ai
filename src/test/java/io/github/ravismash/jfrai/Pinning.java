package io.github.ravismash.jfrai;

/**
 * Ways to pin a virtual thread for the tests. Blocking in a class initializer pins on every JDK,
 * also after JEP 491 (JDK 24) stopped synchronized from pinning. Each class pins once, on first use.
 */
final class Pinning {
    private Pinning() {}

    static volatile long millis = 300;

    static final class InitA { static { FakeChatModel.sleep(millis); } static void touch() {} }
    static final class InitB { static { FakeChatModel.sleep(millis); } static void touch() {} }
    static final class InitC { static { FakeChatModel.sleep(millis); } static void touch() {} }
    static final class InitD { static { FakeChatModel.sleep(millis); } static void touch() {} }
    static final class InitE { static { FakeChatModel.sleep(millis); } static void touch() {} }
    static final class InitF { static { FakeChatModel.sleep(millis); } static void touch() {} }
}

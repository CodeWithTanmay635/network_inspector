package dev.tanmay.networkinspector;

import lombok.Getter;

@Getter
public enum FaultType {
    NONE(false),
    DELAY(false),
    SILENT_DROP(true),
    TCP_RESET(true),
    STATUS_OVERRIDE(true),
    CORRUPT_FARMING(false),
    CORRUPT_FRAMING(false);

    private final boolean shortCircuitsUpStream;
    FaultType(boolean shortCircuitsUpStream) {
        this.shortCircuitsUpStream = shortCircuitsUpStream;
    }

}

//In Java, an enum constant declaration acts as an implicit constructor invocation,
//where each constant listed in the enum body passes arguments to initialize itself
//as a public static final instance of that enum type.
//internally It looks like this


// public final class FaultType extends Enum<FaultType> {
//    public static final FaultType NONE = new FaultType("NONE", 0, false);
//    public static final FaultType DELAY = new FaultType("DELAY", 1, false);
//    public static final FaultType SILENT_DROP = new FaultType("SILENT_DROP", 2, true);
//    // ...
//
//    private final boolean shortCircuitsUpstream;
//
//    // javac silently prepends (String name, int ordinal) and forces private access!
//    private FaultType(String name, int ordinal, boolean shortCircuitsUpstream) {
//        super(name, ordinal);
//        this.shortCircuitsUpstream = shortCircuitsUpstream;
//    }
//}
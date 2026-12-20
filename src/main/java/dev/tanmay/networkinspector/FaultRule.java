package dev.tanmay.networkinspector;

import java.util.UUID;

public record FaultRule(
   String id,
   String hostPattern,
   String pathPrefix,
   FaultType faultType,
   long delayMs,
   int overrideStatus,
   double probability
) {
    private static final FaultRule NO_FAULT = new FaultRule(
            "none",
            "*",
            "/",
            FaultType.NONE,
            0L,
            0,
            0.0
    );
    public FaultRule{
        if(id == null || id.isBlank()){
            id = UUID.randomUUID().toString();
        }
        if(hostPattern == null || hostPattern.isBlank()){
            throw new IllegalArgumentException("hostPattern cannot be null or blank");
        }
        pathPrefix = (pathPrefix == null || pathPrefix.isBlank()) ? "/" : pathPrefix;
        faultType = (faultType == null)  ? FaultType.NONE : faultType;

        if(delayMs < 0){
            throw new IllegalArgumentException("delayMs must be >= 0, got: " + delayMs);
        }
        if(faultType == FaultType.STATUS_OVERRIDE && (overrideStatus < 100 || overrideStatus > 599)) {
            throw new IllegalArgumentException("overrideStatus must be 100 or 599, got: " + overrideStatus);
        }
        if(Double.isNaN(probability) || probability < 0.0 || probability > 1.0) {
            throw new IllegalArgumentException("probability must be between 0.0 and 1.0, got: " + probability);
        }




    }

    public static FaultRule none() {
        return NO_FAULT;
    }

    public static FaultRule delay(String hostPattern, String pathPrefix,
                                  long delayMs, double probability) {
        return new FaultRule(
                UUID.randomUUID().toString(),
                hostPattern,
                pathPrefix,
                FaultType.DELAY,
                delayMs,
                0,
                probability
        );
    }

    public static FaultRule statusOverride(String hostPattern, String pathPrefix,
                                           int overrideStatus, double probability) {
        return new FaultRule(
                UUID.randomUUID().toString(),
                hostPattern,
                pathPrefix,
                FaultType.STATUS_OVERRIDE,
                0L,
                overrideStatus,
                probability
        );
    }

}


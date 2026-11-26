package com.topodroid.store;

public final class StoreException extends RuntimeException {
  public StoreException(String message) { super(message); }
  private StoreException(String message, Throwable cause) { super(message, cause); }
  /** A write cannot reach the gateway if the project is already closed or unavailable. */
  public static StoreException unavailable() {
    return reported(new StoreException("Project is unavailable"));
  }

  public static StoreException reported(Throwable cause) {
    StoreException failure = wrap(cause);
    try { StoreFailureHandler.report(failure); }
    catch (RuntimeException handlerFailure) { if (handlerFailure != failure) failure.addSuppressed(handlerFailure); }
    return failure;
  }

  static StoreException wrap(Throwable failure) {
    return failure instanceof StoreException ? (StoreException)failure
        : new StoreException("Could not write project: " + failure.getMessage(), failure);
  }
}

package com.topodroid.store;

public final class StoreException extends RuntimeException {
  public StoreException(String message) { super(message); }
  private StoreException(String message, Throwable cause) { super(message, cause); }
  static StoreException wrap(Throwable failure) {
    return failure instanceof StoreException ? (StoreException)failure
        : new StoreException("Could not write project: " + failure.getMessage(), failure);
  }
}

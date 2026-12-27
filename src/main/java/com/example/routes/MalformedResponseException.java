package com.example.routes;

/**
 * Thrown when a downstream system returns a successful status but an unusable payload.
 */
public class MalformedResponseException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message names the downstream system and the problem, without the payload itself
   */
  public MalformedResponseException(String message) {
    super(message);
  }
}

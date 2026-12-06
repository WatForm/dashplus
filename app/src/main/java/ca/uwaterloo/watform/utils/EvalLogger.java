package ca.uwaterloo.watform.utils;

import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

public class EvalLogger {
  private final Logger logger;
  private int depth = 0;

  public EvalLogger(Logger logger) {
    this.logger = logger;
  }

  public void enter(Supplier<String> message) {
    if (!logger.isLoggable(Level.FINE)) return;
    log("--> ", message);
    depth++;
  }

  public void exit(Supplier<String> message) {
    if (!logger.isLoggable(Level.FINE)) return;
    depth--;
    log("<-- ", message);
  }

  private void log(String prefix, Supplier<String> message) {
    logger.fine("  ".repeat(depth) + prefix + message.get());
  }
}

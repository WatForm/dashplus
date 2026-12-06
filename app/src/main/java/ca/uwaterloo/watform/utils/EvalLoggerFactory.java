package ca.uwaterloo.watform.utils;

import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;

public class EvalLoggerFactory {
  private record LoggerKey(String fileName, boolean debug) {}

  private static final Map<LoggerKey, EvalLogger> loggerTable = new HashMap<>();

  private EvalLoggerFactory() {}

  // Share indentation between formula and set visitors using the same trace.
  public static EvalLogger make(String fileName, boolean debug) {
    return loggerTable.computeIfAbsent(
        new LoggerKey(fileName, debug),
        key ->
            new EvalLogger(
                CustomLoggerFactory.make(
                    key.fileName(),
                    key.debug(),
                    key.debug() ? Level.ALL : Level.OFF,
                    new PlainFormatter())));
  }
}

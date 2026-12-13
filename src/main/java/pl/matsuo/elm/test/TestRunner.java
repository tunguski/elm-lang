package pl.matsuo.elm.test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeoutException;
import pl.matsuo.elm.ast.Decl;
import pl.matsuo.elm.ast.Module;
import pl.matsuo.elm.interp.Apply;
import pl.matsuo.elm.interp.Project;
import pl.matsuo.elm.interp.Thunk;
import pl.matsuo.elm.parser.Parser;
import pl.matsuo.elm.runtime.ElmData;
import pl.matsuo.elm.runtime.ElmList;
import pl.matsuo.elm.runtime.ElmUnit;
import pl.matsuo.elm.util.Resources;

/**
 * Discovers and runs Elm tests. The bundled {@code Test}/{@code Expect} modules let a file expose
 * top-level {@code Test} values (built with {@code test}/{@code describe}); the runner evaluates
 * every such value on the JIT interpreter, applies each test body to {@code ()}, and reports each
 * {@code Expect.Expectation} as a pass or a failure with its message.
 */
public final class TestRunner {

  private TestRunner() {}

  /** The outcome of a run: counts, a human-readable report, and (when coverage was tracked) an HTML
   * coverage report; non-zero exit iff something failed. */
  public record Result(int passed, int failed, int skipped, String report, String coverageHtml) {
    public Result(int passed, int failed, int skipped, String report) {
      this(passed, failed, skipped, report, null);
    }

    public int exitCode() {
      return failed == 0 ? 0 : 1;
    }
  }

  /** Run options: how many random inputs each {@code fuzz} test gets, the seed that makes those
   * inputs reproducible, an optional case-insensitive substring filter on a test's full path,
   * whether to report which top-level functions of the test files the suite exercised, and the
   * report format ({@code "console"} / {@code "tap"} / {@code "junit"} / {@code "json"}). */
  public record Options(
      int fuzzRuns,
      long seed,
      String filter,
      boolean coverage,
      String report,
      long timeoutMs,
      pl.matsuo.elm.config.Extensions extensions) {
    public static final Options DEFAULTS =
        new Options(100, 0x5eedL, null, false, "console", 0, pl.matsuo.elm.config.Extensions.STANDARD);

    public Options(
        int fuzzRuns, long seed, String filter, boolean coverage, String report, long timeoutMs) {
      this(fuzzRuns, seed, filter, coverage, report, timeoutMs, pl.matsuo.elm.config.Extensions.STANDARD);
    }

    public Options(int fuzzRuns, long seed, String filter) {
      this(fuzzRuns, seed, filter, false, "console", 0, pl.matsuo.elm.config.Extensions.STANDARD);
    }

    public Options(int fuzzRuns, long seed, String filter, boolean coverage) {
      this(fuzzRuns, seed, filter, coverage, "console", 0, pl.matsuo.elm.config.Extensions.STANDARD);
    }

    public Options(int fuzzRuns, long seed, String filter, boolean coverage, String report) {
      this(fuzzRuns, seed, filter, coverage, report, 0, pl.matsuo.elm.config.Extensions.STANDARD);
    }
  }

  /** One test's outcome. */
  private enum Outcome {
    PASS,
    FAIL,
    SKIP
  }

  /** A single test result: its full path, outcome, an optional failure message and an optional
   * detail (e.g. a fuzz test's run count). */
  private record Case(String name, Outcome outcome, String message, String detail) {}

  private static final String TEST_LIB = Resources.read("/elm/lib/Test.elm");
  private static final String EXPECT_LIB = Resources.read("/elm/lib/Expect.elm");
  private static final String FUZZ_LIB = Resources.read("/elm/lib/Fuzz.elm");

  /** Runs every top-level {@code Test} value found in {@code userSources} with default options. */
  public static Result run(List<String> userSources) {
    return run(userSources, Options.DEFAULTS);
  }

  /** Runs every top-level {@code Test} value found in {@code userSources}. */
  public static Result run(List<String> userSources, Options opts) {
    return run(userSources, List.of(), opts);
  }

  /**
   * Runs every top-level {@code Test} value found in {@code userSources}. {@code projectSources} are
   * the application's own modules (its {@code source-directories}), loaded so the tests' imports
   * resolve but NOT themselves scanned for {@code Test} values.
   */
  public static Result run(List<String> userSources, List<String> projectSources, Options opts) {
    List<String> all = new ArrayList<>(userSources);
    all.addAll(projectSources);
    all.add(TEST_LIB);
    all.add(EXPECT_LIB);
    all.add(FUZZ_LIB);
    pl.matsuo.elm.config.Extensions ext =
        opts.extensions() == null ? pl.matsuo.elm.config.Extensions.STANDARD : opts.extensions();
    // Determine user module names without full AST parsing (just the module header line).
    java.util.Set<String> userModuleNames = new java.util.LinkedHashSet<>();
    for (String src : userSources) {
      userModuleNames.add(extractModuleName(src));
    }
    Project project =
        opts.coverage()
            ? Project.loadWithCoverage(all, userModuleNames, ext)
            : Project.load(ext, all.toArray(new String[0]));

    List<ElmData> suites = new ArrayList<>();
    java.util.Map<String, Module> loaded = project.modules();
    for (String modName : userModuleNames) {
      Module m = loaded.get(modName);
      if (m == null) continue;
      for (Decl d : m.decls()) {
        if (d instanceof Decl.Value v && v.params().isEmpty()) {
          Object val;
          try {
            val = project.value(m.name(), v.name());
          } catch (RuntimeException e) {
            continue; // not evaluable in isolation — not a test value
          }
          if (val instanceof ElmData t && isTest(t)) {
            suites.add(t);
          }
        }
      }
    }

    // If any test is marked `Test.only`, the run focuses on those: everything else is skipped.
    boolean onlyMode = suites.stream().anyMatch(TestRunner::hasOnly);
    List<Case> cases = new ArrayList<>();
    long start = System.nanoTime();
    for (ElmData t : suites) {
      walk("", t, cases, opts, !onlyMode);
    }
    long ms = (System.nanoTime() - start) / 1_000_000;
    int passed = (int) cases.stream().filter(c -> c.outcome() == Outcome.PASS).count();
    int failed = (int) cases.stream().filter(c -> c.outcome() == Outcome.FAIL).count();
    int skipped = (int) cases.stream().filter(c -> c.outcome() == Outcome.SKIP).count();
    String coverage = opts.coverage() ? project.coverageReport() : null;
    String coverageHtml = opts.coverage() ? project.coverageHtml() : null;
    String report =
        switch (opts.report()) {
          case "tap" -> tap(cases);
          case "junit" -> junit(cases, ms);
          case "json" -> json(cases);
          default -> console(cases, passed, failed, skipped, ms, coverage);
        };
    return new Result(passed, failed, skipped, report, coverageHtml);
  }

  private static String extractModuleName(String src) {
    int len = src.length();
    int i = 0;
    while (i < len) {
      int nl = src.indexOf('\n', i);
      int end = nl < 0 ? len : nl;
      int s = i;
      while (s < end && src.charAt(s) <= ' ') s++;
      if (src.startsWith("module ", s)
          || src.startsWith("port module ", s)
          || src.startsWith("effect module ", s)) {
        int mIdx = src.indexOf("module ", s) + 7;
        while (mIdx < end && src.charAt(mIdx) <= ' ') mIdx++;
        int mEnd = mIdx;
        while (mEnd < end && (Character.isLetterOrDigit(src.charAt(mEnd)) || src.charAt(mEnd) == '.' || src.charAt(mEnd) == '_')) {
          mEnd++;
        }
        if (mEnd > mIdx) return src.substring(mIdx, mEnd);
      }
      if (nl < 0) break;
      i = nl + 1;
    }
    return "Main";
  }

  /** Shared cached daemon pool for test timeouts: reuses worker threads across unit tests instead
   *  of spawning and tearing down a fresh OS thread per test. */
  private static final java.util.concurrent.ExecutorService TIMEOUT_POOL =
      java.util.concurrent.Executors.newCachedThreadPool(
          r -> {
            Thread thread = new Thread(r, "elm-test");
            thread.setDaemon(true);
            return thread;
          });

  /** Fuzz runs at or above this count are evaluated in parallel (the interpreter is thread-safe for
   * the pure property evaluation; below this the thread-pool overhead isn't worth it). */
  private static final int PARALLEL_THRESHOLD = 64;

  /** Runs {@code task} under a wall-clock budget. {@code timeoutMs <= 0} disables the limit. On
   *  overrun a {@link TimeoutException} is thrown (and the runaway thread, which a tight interpreter
   *  loop won't interrupt cooperatively, is abandoned as a daemon so it can't block JVM exit). */
  private static <T> T withTimeout(long timeoutMs, Callable<T> task) throws TimeoutException {
    if (timeoutMs <= 0) {
      try {
        return task.call();
      } catch (RuntimeException | Error e) {
        throw e;
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    }
    java.util.concurrent.Future<T> f = TIMEOUT_POOL.submit(task);
    try {
      return f.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
    } catch (TimeoutException te) {
      f.cancel(true);
      throw te;
    } catch (java.util.concurrent.ExecutionException ee) {
      Throwable c = ee.getCause();
      if (c instanceof RuntimeException re) {
        throw re;
      }
      if (c instanceof Error er) {
        throw er;
      }
      throw new RuntimeException(c);
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt();
      throw new RuntimeException(ie);
    }
  }

  /** A fuzz failure for one input: the reason (the rendered offending value, or an error message),
   * and whether it came from a thrown error rather than a failed expectation. */
  private record Failure(String reason, boolean error) {}

  /** Evaluates the property on one seed; returns null if it passed, else the failure. */
  private static Failure fuzzOutcome(Object body, long seed) {
    Object expectation;
    try {
      expectation = Thunk.resolve(Apply.apply(body, seed));
    } catch (RuntimeException e) {
      return new Failure(e.getMessage(), true);
    }
    if (expectation instanceof ElmData ed && ed.ctor().equals("Pass")) {
      return null;
    }
    String reason =
        expectation instanceof ElmData ed && ed.args().length > 0
            ? String.valueOf(Thunk.resolve(ed.arg(0)))
            : "failed";
    return new Failure(reason, false);
  }

  private static boolean isTest(ElmData d) {
    return switch (d.ctor()) {
      case "UnitTest", "Labeled", "FuzzTest", "FuzzWith", "Only", "Skip", "Todo" -> true;
      default -> false;
    };
  }

  /** Whether {@code t} contains a {@code Test.only} anywhere (which puts the run in focus mode). */
  private static boolean hasOnly(ElmData t) {
    return switch (t.ctor()) {
      case "Only" -> true;
      case "Skip" -> Thunk.resolve(t.arg(0)) instanceof ElmData c && hasOnly(c);
      case "Labeled" -> {
        if (Thunk.resolve(t.arg(1)) instanceof ElmList kids) {
          for (Object kid : kids.toJava()) {
            if (Thunk.resolve(kid) instanceof ElmData kt && hasOnly(kt)) {
              yield true;
            }
          }
        }
        yield false;
      }
      default -> false;
    };
  }

  private static void walk(String prefix, ElmData t, List<Case> cases, Options opts, boolean active) {
    switch (t.ctor()) {
      case "Labeled" -> {
        String label = String.valueOf(Thunk.resolve(t.arg(0)));
        String p = label.isEmpty() ? prefix : prefix + label + " › ";
        if (Thunk.resolve(t.arg(1)) instanceof ElmList kids) {
          for (Object kid : kids.toJava()) {
            if (Thunk.resolve(kid) instanceof ElmData kt) {
              walk(p, kt, cases, opts, active);
            }
          }
        }
      }
      case "Only" -> {
        // Focused: tests inside run regardless of focus mode (this is what focus selects).
        if (Thunk.resolve(t.arg(0)) instanceof ElmData child) {
          walk(prefix, child, cases, opts, true);
        }
      }
      case "Skip" -> {
        // Everything inside is reported as skipped, never run.
        if (Thunk.resolve(t.arg(0)) instanceof ElmData child) {
          markSkipped(prefix, child, cases);
        }
      }
      case "Todo" -> {
        String desc = String.valueOf(Thunk.resolve(t.arg(0)));
        if (!active) {
          cases.add(new Case(prefix + desc, Outcome.SKIP, null, null));
        } else {
          cases.add(new Case(prefix + desc, Outcome.FAIL, "TODO: " + desc, null));
        }
      }
      case "UnitTest" -> {
        String desc = String.valueOf(Thunk.resolve(t.arg(0)));
        if (!active || filteredOut(prefix + desc, opts)) {
          cases.add(new Case(prefix + desc, Outcome.SKIP, null, null));
          return;
        }
        Object expectation;
        try {
          Object body = Thunk.resolve(t.arg(1));
          expectation =
              withTimeout(opts.timeoutMs(), () -> Thunk.resolve(Apply.apply(body, ElmUnit.INSTANCE)));
        } catch (TimeoutException te) {
          cases.add(new Case(prefix + desc, Outcome.FAIL,
              "timed out after " + opts.timeoutMs() + "ms", null));
          return;
        } catch (RuntimeException e) {
          cases.add(new Case(prefix + desc, Outcome.FAIL, "error: " + e.getMessage(), null));
          return;
        }
        cases.add(record(prefix + desc, expectation));
      }
      case "FuzzTest" -> {
        String desc = String.valueOf(Thunk.resolve(t.arg(0)));
        if (!active || filteredOut(prefix + desc, opts)) {
          cases.add(new Case(prefix + desc, Outcome.SKIP, null, null));
          return;
        }
        runFuzz(prefix + desc, Thunk.resolve(t.arg(1)), opts.fuzzRuns(), opts, cases);
      }
      case "FuzzWith" -> {
        // Test.fuzzWith { runs } …: a per-test run count overriding the default.
        String desc = String.valueOf(Thunk.resolve(t.arg(0)));
        if (!active || filteredOut(prefix + desc, opts)) {
          cases.add(new Case(prefix + desc, Outcome.SKIP, null, null));
          return;
        }
        int runs = ((Number) Thunk.resolve(t.arg(1))).intValue();
        runFuzz(prefix + desc, Thunk.resolve(t.arg(2)), runs, opts, cases);
      }
      default -> {}
    }
  }

  /** Runs a fuzz property over {@code runCount} deterministic seeds and records the result, reporting
   *  the lowest-index failure (matching a sequential stop-at-first-failure run). */
  private static void runFuzz(
      String name, Object body, int runCount, Options opts, List<Case> cases) {
    long[] seeds = new long[Math.max(0, runCount)];
    java.util.Random rng = new java.util.Random(opts.seed());
    for (int i = 0; i < seeds.length; i++) {
      seeds[i] = rng.nextInt(); // a 32-bit Elm Int the Fuzzer scrambles
    }
    // Coverage flags are volatile booleans (lock-free, thread-safe), so parallel fuzzing works
    // both with and without coverage, with early-abort once an earlier seed fails.
    boolean parallel = seeds.length >= PARALLEL_THRESHOLD;
    Failure failure;
    if (parallel) {
      java.util.concurrent.atomic.AtomicInteger firstFailIdx =
          new java.util.concurrent.atomic.AtomicInteger(Integer.MAX_VALUE);
      java.util.concurrent.ConcurrentSkipListMap<Integer, Failure> fails =
          new java.util.concurrent.ConcurrentSkipListMap<>();
      java.util.stream.IntStream.range(0, seeds.length)
          .parallel()
          .forEach(
              i -> {
                if (i >= firstFailIdx.get()) {
                  return;
                }
                Failure f = fuzzOutcome(body, seeds[i]);
                if (f != null) {
                  fails.put(i, f);
                  firstFailIdx.accumulateAndGet(i, Math::min);
                }
              });
      failure = fails.isEmpty() ? null : fails.firstEntry().getValue();
    } else {
      failure = null;
      for (int i = 0; i < seeds.length && failure == null; i++) {
        failure = fuzzOutcome(body, seeds[i]);
      }
    }

    if (failure == null) {
      cases.add(new Case(name, Outcome.PASS, null, runCount + " passed"));
    } else if (failure.error) {
      cases.add(new Case(name, Outcome.FAIL, "error: " + failure.reason, null));
    } else {
      // The whole run is deterministic from the master seed, so re-running with it reproduces it.
      String reason = failure.reason + " (reproduce with --seed " + opts.seed() + ")";
      cases.add(new Case(name + " (fuzz)", Outcome.FAIL, reason, null));
    }
  }

  /** Records every test under a {@code Test.skip} as a skipped case (without running it). */
  private static void markSkipped(String prefix, ElmData t, List<Case> cases) {
    switch (t.ctor()) {
      case "Labeled" -> {
        String label = String.valueOf(Thunk.resolve(t.arg(0)));
        String p = label.isEmpty() ? prefix : prefix + label + " › ";
        if (Thunk.resolve(t.arg(1)) instanceof ElmList kids) {
          for (Object kid : kids.toJava()) {
            if (Thunk.resolve(kid) instanceof ElmData kt) {
              markSkipped(p, kt, cases);
            }
          }
        }
      }
      case "Only", "Skip" -> {
        if (Thunk.resolve(t.arg(0)) instanceof ElmData child) {
          markSkipped(prefix, child, cases);
        }
      }
      case "UnitTest", "FuzzTest", "FuzzWith", "Todo" ->
          cases.add(new Case(prefix + String.valueOf(Thunk.resolve(t.arg(0))), Outcome.SKIP, null, null));
      default -> {}
    }
  }

  /** Whether a test's full path fails the (case-insensitive substring) filter, if one is set. */
  private static boolean filteredOut(String fullPath, Options opts) {
    return opts.filter() != null
        && !fullPath.toLowerCase().contains(opts.filter().toLowerCase());
  }

  /** Turns a resolved {@code Expectation} (Pass / Fail message) into a pass or failure case. */
  private static Case record(String name, Object expectation) {
    if (expectation instanceof ElmData ed && ed.ctor().equals("Pass")) {
      return new Case(name, Outcome.PASS, null, null);
    }
    String reason =
        expectation instanceof ElmData ed && ed.args().length > 0
            ? String.valueOf(Thunk.resolve(ed.arg(0)))
            : "failed";
    return new Case(name, Outcome.FAIL, reason, null);
  }

  // --- reporters ---------------------------------------------------------

  private static String console(
      List<Case> cases, int passed, int failed, int skipped, long ms, String coverage) {
    StringBuilder b = new StringBuilder();
    for (Case c : cases) {
      if (c.outcome() == Outcome.SKIP) {
        continue;
      }
      if (c.outcome() == Outcome.PASS) {
        b.append("✓ ").append(c.name());
        if (c.detail() != null) {
          b.append(" (").append(c.detail()).append(")");
        }
        b.append("\n");
      } else {
        b.append("✗ ").append(c.name()).append("\n    ")
            .append(c.message().replace("\n", "\n    ")).append("\n");
      }
    }
    b.append("\n").append(passed + failed).append(" tests, ").append(passed).append(" passed, ")
        .append(failed).append(" failed");
    if (skipped > 0) {
      b.append(", ").append(skipped).append(" skipped");
    }
    b.append(" (in ").append(ms).append(" ms)\n");
    if (coverage != null) {
      b.append("\nCoverage (test-file functions):\n").append(coverage);
    }
    return b.toString();
  }

  /** Test Anything Protocol (skips counted as `ok … # SKIP`). */
  private static String tap(List<Case> cases) {
    StringBuilder b = new StringBuilder("TAP version 13\n1..").append(cases.size()).append("\n");
    for (int i = 0; i < cases.size(); i++) {
      Case c = cases.get(i);
      int n = i + 1;
      switch (c.outcome()) {
        case PASS -> b.append("ok ").append(n).append(" - ").append(c.name()).append("\n");
        case SKIP -> b.append("ok ").append(n).append(" - ").append(c.name()).append(" # SKIP\n");
        case FAIL ->
            b.append("not ok ").append(n).append(" - ").append(c.name()).append("\n")
                .append("  ---\n  message: ").append(c.message().replace("\n", " ")).append("\n  ...\n");
      }
    }
    return b.toString();
  }

  /** JUnit XML (a single <testsuite>), for CI ingestion. */
  private static String junit(List<Case> cases, long ms) {
    long failed = cases.stream().filter(c -> c.outcome() == Outcome.FAIL).count();
    long skipped = cases.stream().filter(c -> c.outcome() == Outcome.SKIP).count();
    StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    b.append("<testsuite name=\"elm-test\" tests=\"").append(cases.size()).append("\" failures=\"")
        .append(failed).append("\" skipped=\"").append(skipped).append("\" time=\"")
        .append(ms / 1000.0).append("\">\n");
    for (Case c : cases) {
      b.append("  <testcase name=\"").append(xml(c.name())).append("\">");
      if (c.outcome() == Outcome.FAIL) {
        b.append("<failure>").append(xml(c.message())).append("</failure>");
      } else if (c.outcome() == Outcome.SKIP) {
        b.append("<skipped/>");
      }
      b.append("</testcase>\n");
    }
    return b.append("</testsuite>\n").toString();
  }

  /** A compact JSON object: counts plus a per-test array. */
  private static String json(List<Case> cases) {
    StringBuilder b = new StringBuilder("{\"tests\":[");
    for (int i = 0; i < cases.size(); i++) {
      Case c = cases.get(i);
      if (i > 0) {
        b.append(",");
      }
      b.append("{\"name\":\"").append(jsonStr(c.name())).append("\",\"status\":\"")
          .append(c.outcome().name().toLowerCase()).append("\"");
      if (c.message() != null) {
        b.append(",\"message\":\"").append(jsonStr(c.message())).append("\"");
      }
      b.append("}");
    }
    long pass = cases.stream().filter(c -> c.outcome() == Outcome.PASS).count();
    long fail = cases.stream().filter(c -> c.outcome() == Outcome.FAIL).count();
    long skip = cases.stream().filter(c -> c.outcome() == Outcome.SKIP).count();
    return b.append("],\"passed\":").append(pass).append(",\"failed\":").append(fail)
        .append(",\"skipped\":").append(skip).append("}\n").toString();
  }

  private static String xml(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
  }

  private static String jsonStr(String s) {
    return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t");
  }
}

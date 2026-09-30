package pl.matsuo.elm.codegen.ts;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import pl.matsuo.elm.error.ElmRuntimeError;

/**
 * The front-end framework a generated project renders through.
 *
 * <p>Deliberately thin. Compiling Elm to TypeScript is framework-neutral — {@code Html.div attrs
 * kids} is a function call, and {@link TsCompiler} emits the same call whoever renders it. What
 * changes between React, Mithril and Angular is the <em>implementation</em> of the runtime modules
 * that call reaches ({@code Html}, {@code Html.Attributes}, {@code Html.Events}, {@code Browser})
 * and the project scaffold around it. So a target is a choice of runtime directories plus npm
 * dependencies, not a second code generator.
 *
 * <p>Runtime directories are bundled classpath resources. Each carries a {@code manifest.txt}
 * listing its files, one relative path per line, because a directory inside a JAR cannot be walked.
 * Roots are copied in order and a later root may replace a file from an earlier one — which is
 * exactly how each framework overrides the neutral {@code Html} stub with its own.
 */
public interface FrameworkTarget {

  /** The {@code --framework} value that selects this target. */
  String id();

  /** Runtime resource roots copied into the project, in order; later entries override earlier. */
  List<String> runtimeRoots();

  /** Scaffold resource root: package.json, tsconfig, index.html, the entry module. */
  String scaffoldRoot();

  /** npm runtime dependencies the scaffold declares, as name to semver range. */
  Map<String, String> dependencies();

  /** npm dev dependencies, on top of the ones every target needs (Vite, TypeScript). */
  default Map<String, String> devDependencies() {
    return Map.of();
  }

  /** Returns the target with this id. */
  static FrameworkTarget of(String id) {
    return switch (id) {
      case "react" -> REACT;
      case "mithril" -> MITHRIL;
      case "angular" -> ANGULAR;
      default ->
          throw new ElmRuntimeError(
              "unknown --framework: " + id + " (expected react, mithril or angular)");
    };
  }

  /** The ids {@link #of} accepts, for CLI help and error messages. */
  static List<String> ids() {
    return List.of("react", "mithril", "angular");
  }

  FrameworkTarget REACT =
      new FrameworkTarget() {
        @Override
        public String id() {
          return "react";
        }

        @Override
        public List<String> runtimeRoots() {
          return List.of("/elm/ts/core", "/elm/ts/react");
        }

        @Override
        public String scaffoldRoot() {
          return "/elm/ts/scaffold/react";
        }

        @Override
        public Map<String, String> dependencies() {
          Map<String, String> deps = new LinkedHashMap<>();
          deps.put("react", "^18.3.1");
          deps.put("react-dom", "^18.3.1");
          return deps;
        }

        @Override
        public Map<String, String> devDependencies() {
          Map<String, String> deps = new LinkedHashMap<>();
          deps.put("@types/react", "^18.3.12");
          deps.put("@types/react-dom", "^18.3.1");
          deps.put("@vitejs/plugin-react", "^4.3.4");
          return deps;
        }
      };

  FrameworkTarget MITHRIL =
      new FrameworkTarget() {
        @Override
        public String id() {
          return "mithril";
        }

        @Override
        public List<String> runtimeRoots() {
          return List.of("/elm/ts/core", "/elm/ts/mithril");
        }

        @Override
        public String scaffoldRoot() {
          return "/elm/ts/scaffold/mithril";
        }

        @Override
        public Map<String, String> dependencies() {
          return Map.of("mithril", "^2.2.7");
        }

        @Override
        public Map<String, String> devDependencies() {
          return Map.of("@types/mithril", "^2.2.7");
        }
      };

  FrameworkTarget ANGULAR =
      new FrameworkTarget() {
        @Override
        public String id() {
          return "angular";
        }

        @Override
        public List<String> runtimeRoots() {
          return List.of("/elm/ts/core", "/elm/ts/angular");
        }

        @Override
        public String scaffoldRoot() {
          return "/elm/ts/scaffold/angular";
        }

        @Override
        public Map<String, String> dependencies() {
          Map<String, String> deps = new LinkedHashMap<>();
          deps.put("@angular/core", "^19.0.0");
          deps.put("@angular/common", "^19.0.0");
          deps.put("@angular/platform-browser", "^19.0.0");
          // A runtime dependency, not a build-time one: the generated project has no external
          // templates or styles, so it is built with plain Vite and Angular compiles the one
          // component template at startup.
          deps.put("@angular/compiler", "^19.0.0");
          deps.put("rxjs", "^7.8.1");
          deps.put("zone.js", "^0.15.0");
          return deps;
        }

      };
}

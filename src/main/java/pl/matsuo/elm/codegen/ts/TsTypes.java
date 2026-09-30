package pl.matsuo.elm.codegen.ts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import pl.matsuo.elm.ast.Type;

/**
 * Maps Elm's surface {@link Type} onto {@link TsType}.
 *
 * <p>One mapping is not fixed here: a <em>user</em> type name has to be resolved to the module that
 * declares it, so the emitted file imports it — that is what the {@link Resolver} does.
 *
 * <p>The view types {@code Html} and {@code Attribute} are <em>not</em> special-cased per framework.
 * They are ordinary runtime types, and each {@link FrameworkTarget} ships its own definition of
 * them (a React node, a Mithril vnode, an Angular fragment). That keeps this translation — and the
 * whole of {@link TsCompiler} — framework-neutral: {@code Html.div attrs kids} is a function call
 * whichever framework ends up rendering it.
 */
public final class TsTypes {

  /** Resolves an Elm type name to the TypeScript name to emit, recording any import it needs. */
  public interface Resolver {
    /**
     * @param module the qualifier written in the source ({@code Types} in {@code Types.Ticket}), or
     *     null when the name was written unqualified
     * @param name the type's simple name
     * @return the TypeScript name to emit, e.g. {@code Ticket} or {@code $Types.Ticket}
     */
    String typeName(String module, String name);

    /**
     * Whether the program itself declares or imports this type name. A program is free to declare
     * its own {@code Url} or {@code Value}, and when it does that declaration wins over the runtime
     * type of the same name — so this is checked before the runtime table below.
     */
    boolean declaresType(String name);

    /**
     * Like {@link #typeName}, but for a type the <em>runtime</em> declares, so {@code module} is a
     * runtime module name and never an import alias.
     *
     * <p>They have to be separate: a program is free to write {@code import Notebook.Kernel as
     * Kernel}, and resolving the runtime's own {@code Kernel.Tuple2} through the alias table would
     * then look for it in the program's module.
     */
    String runtimeTypeName(String module, String name);
  }

  /** Elm primitives that map onto a TypeScript primitive rather than a runtime type. */
  private static final Map<String, TsType> PRIMITIVES =
      Map.of(
          "Int", TsType.NUMBER,
          "Float", TsType.NUMBER,
          "String", TsType.STRING,
          "Bool", TsType.BOOLEAN,
          "Never", TsType.NEVER);

  /**
   * Types the runtime declares, and the runtime module each lives in. The value model's types all
   * sit in {@code Kernel} and are re-exported by the module that owns them in Elm, so one import
   * covers them; the view types live in {@code Html}, which is the file each framework target
   * overrides.
   */
  private static final Map<String, String> RUNTIME_TYPES =
      Map.ofEntries(
          Map.entry("Unit", "Kernel"),
          Map.entry("Shader", "Kernel"),
          Map.entry("Char", "Char"),
          Map.entry("List", "List"),
          Map.entry("Maybe", "Maybe"),
          Map.entry("Result", "Result"),
          Map.entry("Order", "Basics"),
          Map.entry("Dict", "Dict"),
          Map.entry("Set", "Set"),
          Map.entry("Array", "Array"),
          Map.entry("Cmd", "Platform.Cmd"),
          Map.entry("Sub", "Platform.Sub"),
          Map.entry("Html", "Html"),
          Map.entry("Svg", "Html"),
          Map.entry("Attribute", "Html"),
          Map.entry("Program", "Browser"),
          Map.entry("Task", "Task"),
          Map.entry("Decoder", "Json.Decode"),
          Map.entry("Value", "Json.Encode"),
          Map.entry("Posix", "Time"),
          Map.entry("Zone", "Time"),
          Map.entry("Month", "Time"),
          Map.entry("Weekday", "Time"),
          Map.entry("Generator", "Random"),
          Map.entry("Seed", "Random"),
          Map.entry("Url", "Url"),
          Map.entry("Protocol", "Url"),
          Map.entry("Key", "Browser.Navigation"),
          Map.entry("File", "File"),
          Map.entry("Document", "Browser"),
          Map.entry("UrlRequest", "Browser"),
          Map.entry("Header", "Http"),
          Map.entry("Body", "Http"),
          Map.entry("Expect", "Http"),
          Map.entry("Visibility", "Browser.Events"),
          Map.entry("Viewport", "Browser.Dom"),
          Map.entry("Element", "Browser.Dom"),
          Map.entry("ProcessId", "Process"),
          Map.entry("ZoneName", "Time"),
          Map.entry("Era", "Time"));

  private final Resolver resolver;

  public TsTypes(Resolver resolver) {
    this.resolver = resolver;
  }

  /** The TypeScript type for an Elm type expression. */
  public TsType convert(Type t) {
    return switch (t) {
      case Type.Var v -> new TsType.Var(typeVar(v.name()));
      case Type.Unit ignored -> new TsType.Ref(resolver.runtimeTypeName("Kernel", "Unit"));
      case Type.Arrow a -> new TsType.Fn(List.of(convert(a.from())), convert(a.to()));
      case Type.Tuple tu -> tuple(tu.items());
      case Type.Record r -> record(r);
      case Type.Con c -> con(c);
    };
  }

  /**
   * The TypeScript name for an Elm type variable. Always {@code $}-prefixed: Elm identifiers cannot
   * contain {@code $}, so {@code $msg} can never collide with a type the program declares — and an
   * app that has both {@code type Msg} and {@code view : Model -> Html msg} is the normal case, not
   * an edge one.
   */
  public static String typeVar(String elmName) {
    return "$" + elmName;
  }

  private TsType tuple(List<Type> items) {
    List<TsType> args = items.stream().map(this::convert).toList();
    // Through the resolver like every other runtime type, so the file imports the kernel it names.
    return new TsType.Ref(resolver.runtimeTypeName("Kernel", "Tuple" + items.size()), args);
  }

  private TsType record(Type.Record r) {
    List<TsType.Obj.Field> fields = new ArrayList<>();
    for (Type.Record.Field f : r.fields()) {
      fields.add(new TsType.Obj.Field(f.name(), convert(f.type())));
    }
    TsType obj = new TsType.Obj(fields);
    // `{ base | x : Int }` — the value must satisfy both the row variable and the listed fields.
    return r.base()
        .<TsType>map(b -> new TsType.Inter(List.of(new TsType.Var(typeVar(b)), obj)))
        .orElse(obj);
  }

  private TsType con(Type.Con c) {
    List<TsType> args = c.args().stream().map(this::convert).toList();
    TsType prim = PRIMITIVES.get(c.name());
    if (prim != null && args.isEmpty()) {
      return prim;
    }
    String runtimeModule = c.module() == null && !resolver.declaresType(c.name())
        ? RUNTIME_TYPES.get(c.name())
        : null;
    if (runtimeModule != null) {
      return new TsType.Ref(resolver.runtimeTypeName(runtimeModule, c.name()), args);
    }
    return new TsType.Ref(resolver.typeName(c.module(), c.name()), args);
  }

  /** Flattens a curried Elm arrow type into its parameter list and result. */
  public static List<Type> params(Type t) {
    List<Type> out = new ArrayList<>();
    while (t instanceof Type.Arrow a) {
      out.add(a.from());
      t = a.to();
    }
    return out;
  }

  /** The result type left after {@link #params} has taken every argument. */
  public static Type result(Type t) {
    while (t instanceof Type.Arrow a) {
      t = a.to();
    }
    return t;
  }

  /** The result type after applying {@code n} arguments, or null if the type has too few arrows. */
  public static Type resultAfter(Type t, int n) {
    for (int i = 0; i < n; i++) {
      if (!(t instanceof Type.Arrow a)) {
        return null;
      }
      t = a.to();
    }
    return t;
  }
}

package pl.matsuo.elm.codegen.ts;

import java.util.List;

/**
 * TypeScript expressions, statements and declarations — the tree {@link TsPrinter} renders.
 *
 * <p>Nodes are deliberately syntactic (no desugaring happens here): {@code TsCompiler} decides what
 * to build, a {@code FrameworkTarget} decides what the view parts become, and the printer decides
 * how it reads. Only {@link Expr.Raw}/{@link Stmt.Raw} escape the tree, and they exist for verbatim
 * runtime snippets rather than as a codegen shortcut.
 */
public final class TsAst {

  private TsAst() {}

  /** A function parameter. {@code type} may be null when the annotation is inferred or erased. */
  public record Param(String name, TsType type) {
    public Param(String name) {
      this(name, null);
    }
  }

  // ------------------------------------------------------------- expressions

  public sealed interface Expr {

    /** A numeric literal. {@code integral} keeps {@code 1} from printing as {@code 1.0}. */
    record Num(double value, boolean integral) implements Expr {}

    record Str(String value) implements Expr {}

    record Bool(boolean value) implements Expr {}

    record Null() implements Expr {}

    record Undefined() implements Expr {}

    /** A bare identifier. */
    record Ident(String name) implements Expr {}

    /** Member access {@code obj.name}. */
    record Member(Expr obj, String name) implements Expr {}

    /** Computed access {@code obj[index]}. */
    record Index(Expr obj, Expr index) implements Expr {}

    /** A call, optionally with explicit type arguments. */
    record Call(Expr fn, List<Expr> args, List<TsType> typeArgs) implements Expr {
      public Call(Expr fn, List<Expr> args) {
        this(fn, args, List.of());
      }
    }

    /** An arrow with an expression body. */
    record Arrow(List<Param> params, Expr body, TsType ret) implements Expr {
      public Arrow(List<Param> params, Expr body) {
        this(params, body, null);
      }
    }

    /** An arrow with a statement body. */
    record ArrowBlock(List<Param> params, List<Stmt> body, TsType ret) implements Expr {}

    /** An object literal; entries are properties or spreads. */
    record Obj(List<Entry> entries) implements Expr {
      public sealed interface Entry {
        record Prop(String key, Expr value) implements Entry {}

        record Spread(Expr value) implements Entry {}
      }
    }

    /** An array literal. */
    record Arr(List<Expr> items) implements Expr {}

    /** A spread element inside an array literal or call. */
    record Spread(Expr value) implements Expr {}

    record Ternary(Expr cond, Expr then, Expr els) implements Expr {}

    record Bin(String op, Expr left, Expr right) implements Expr {}

    record Un(String op, Expr operand) implements Expr {}

    /** An {@code as} cast; erased entirely by the JS printer. */
    record Cast(Expr expr, TsType type) implements Expr {}

    /** An immediately-invoked arrow — how a {@code case} or multi-binding {@code let} lands. */
    record Iife(List<Stmt> body, TsType ret) implements Expr {}

    /** A JSX element. A {@code tag} starting uppercase is a component reference. */
    record Jsx(String tag, List<JsxAttr> attrs, List<Expr> children) implements Expr {}

    /** A JSX fragment. */
    record JsxFragment(List<Expr> children) implements Expr {}

    /** Literal text inside JSX: printed without braces, with JSX-significant characters escaped. */
    record JsxText(String text) implements Expr {}

    /** A template literal; {@code quasis.size() == exprs.size() + 1}. */
    record Tpl(List<String> quasis, List<Expr> exprs) implements Expr {}

    /** Verbatim source, for runtime snippets — never to dodge building a node. */
    record Raw(String text) implements Expr {}
  }

  /** A JSX attribute: a named one or a spread. */
  public sealed interface JsxAttr {
    record Named(String name, Expr value) implements JsxAttr {}

    record Spread(Expr value) implements JsxAttr {}
  }

  // -------------------------------------------------------------- statements

  public sealed interface Stmt {

    record Const(String name, TsType type, Expr init) implements Stmt {
      public Const(String name, Expr init) {
        this(name, null, init);
      }
    }

    record Let(String name, TsType type, Expr init) implements Stmt {}

    /** A destructuring binding; {@code pattern} is rendered TS such as {@code [a, b]}. */
    record Destructure(String pattern, Expr init) implements Stmt {}

    record Return(Expr value) implements Stmt {}

    record If(Expr cond, List<Stmt> then, List<Stmt> els) implements Stmt {}

    record While(Expr cond, List<Stmt> body) implements Stmt {}

    record Switch(Expr subject, List<Case> cases) implements Stmt {
      /** A {@code null} label is the {@code default:} clause. */
      public record Case(Expr label, List<Stmt> body) {}
    }

    record Throw(Expr value) implements Stmt {}

    record ExprStmt(Expr expr) implements Stmt {}

    record Raw(String text) implements Stmt {}
  }

  // ------------------------------------------------------------ declarations

  public sealed interface Decl {

    /** A type alias — dropped wholesale by the JS printer. */
    record TypeAlias(boolean exported, String name, List<String> params, TsType body)
        implements Decl {}

    record Const(boolean exported, String name, TsType type, Expr init) implements Decl {}

    record Fn(
        boolean exported,
        String name,
        List<String> typeParams,
        List<Param> params,
        TsType ret,
        List<Stmt> body)
        implements Decl {}

    /** A comment attached to the declaration that follows it. */
    record Comment(String text) implements Decl {}

    record Raw(String text) implements Decl {}
  }

  /**
   * An import. Exactly one shape is used per instance: named, default or namespace. A
   * {@code typeOnly} import is dropped by the JS printer.
   */
  public record Import(
      String from, List<String> named, String defaultName, String namespace, boolean typeOnly) {

    public static Import named(String from, List<String> names) {
      return new Import(from, names, null, null, false);
    }

    public static Import types(String from, List<String> names) {
      return new Import(from, names, null, null, true);
    }

    public static Import namespace(String from, String alias) {
      return new Import(from, List.of(), null, alias, false);
    }

    public static Import defaultOf(String from, String alias) {
      return new Import(from, List.of(), alias, null, false);
    }
  }

  /** One emitted file; {@code path} is relative to the generated project's source root. */
  public record File(String path, List<Import> imports, List<Decl> decls) {}

  // ---------------------------------------------------------------- builders

  public static Expr id(String name) {
    return new Expr.Ident(name);
  }

  public static Expr str(String s) {
    return new Expr.Str(s);
  }

  public static Expr num(long n) {
    return new Expr.Num(n, true);
  }

  public static Expr call(Expr fn, Expr... args) {
    return new Expr.Call(fn, List.of(args));
  }

  public static Expr call(String fn, Expr... args) {
    return new Expr.Call(id(fn), List.of(args));
  }

  public static Expr call(String fn, List<Expr> args) {
    return new Expr.Call(id(fn), args);
  }

  public static Expr dot(Expr obj, String name) {
    return new Expr.Member(obj, name);
  }

  public static Expr at(Expr obj, int i) {
    return new Expr.Index(obj, num(i));
  }
}

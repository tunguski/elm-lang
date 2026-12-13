package pl.matsuo.elm.bytecode;

import java.util.List;
import java.util.Objects;
import pl.matsuo.elm.ast.Pattern;

/**
 * A compiled function/lambda body: its portable {@link Instr} list, parameter patterns, and a debug
 * name. Lazily lowers to a flat-array {@link CompiledChunk} execution plan on first execution.
 */
public final class Chunk {

  private final List<Instr> code;
  private final List<Pattern> params;
  private final String name;
  private volatile CompiledChunk compiled;

  public Chunk(List<Instr> code, List<Pattern> params, String name) {
    this.code = code;
    this.params = params;
    this.name = name;
  }

  public List<Instr> code() {
    return code;
  }

  public List<Pattern> params() {
    return params;
  }

  public String name() {
    return name;
  }

  CompiledChunk compiled() {
    CompiledChunk cc = this.compiled;
    if (cc == null) {
      cc = CompiledChunk.compile(this);
      this.compiled = cc;
    }
    return cc;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof Chunk c
        && Objects.equals(code, c.code)
        && Objects.equals(params, c.params)
        && Objects.equals(name, c.name);
  }

  @Override
  public int hashCode() {
    return Objects.hash(code, params, name);
  }

  @Override
  public String toString() {
    return "Chunk[code=" + code + ", params=" + params + ", name=" + name + "]";
  }
}

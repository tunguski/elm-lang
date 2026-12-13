package pl.matsuo.elm.interp;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.ExplodeLoop;
import com.oracle.truffle.api.nodes.RootNode;
import pl.matsuo.elm.error.ElmRuntimeError;

/**
 * The root of a compiled function, lambda, or top-level expression. Call convention: {@code
 * frame.getArguments()[0]} is the flat {@code Object[]} of captured free variables; {@code
 * frame.getArguments()[1..arity]} are the call arguments, bound directly into {@link VirtualFrame}
 * slots before evaluating {@code body}.
 */
public final class ElmRootNode extends RootNode {

  private final String name;
  @CompilationFinal(dimensions = 1) private final int[] simpleParamSlots;
  @Children private final FramePattern[] complexParamPatterns;
  @Child private ElmNode body;

  public ElmRootNode(
      FrameDescriptor frameDescriptor,
      ElmNode body,
      int[] simpleParamSlots,
      FramePattern[] complexParamPatterns,
      String name) {
    super(null, frameDescriptor);
    this.body = body;
    this.simpleParamSlots = simpleParamSlots;
    this.complexParamPatterns = complexParamPatterns;
    this.name = name;
  }

  @Override
  @ExplodeLoop
  public Object execute(VirtualFrame frame) {
    Object[] args = frame.getArguments();
    if (simpleParamSlots != null) {
      for (int i = 0; i < simpleParamSlots.length; i++) {
        int slot = simpleParamSlots[i];
        if (slot >= 0) {
          ElmNode.writeSlot(frame, slot, args[i + 1]);
        }
      }
    } else if (complexParamPatterns != null) {
      for (int i = 0; i < complexParamPatterns.length; i++) {
        if (!complexParamPatterns[i].match(frame, args[i + 1])) {
          throw matchError(name);
        }
      }
    }
    return body.executeGeneric(frame);
  }

  @Override
  public String getName() {
    return name;
  }

  @CompilerDirectives.TruffleBoundary
  private static ElmRuntimeError matchError(String name) {
    return new ElmRuntimeError("Argument does not match parameter pattern in " + name);
  }
}

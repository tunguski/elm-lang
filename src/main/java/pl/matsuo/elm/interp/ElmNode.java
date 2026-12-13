package pl.matsuo.elm.interp;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.frame.FrameSlotKind;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.UnexpectedResultException;

/**
 * Base class for all Elm expression nodes. Evaluates against a Truffle {@link VirtualFrame} with
 * statically indexed slots so GraalVM scalar-replaces local variables into CPU registers and
 * specializes primitive {@code long}/{@code double}/{@code boolean} paths without boxing.
 */
public abstract class ElmNode extends Node {

  /** Mutable 1-field box used only for recursive {@code let} bindings captured by sibling lambdas. */
  public static final class Cell {
    public Object value;
  }

  public abstract Object executeGeneric(VirtualFrame frame);

  public long executeLong(VirtualFrame frame) throws UnexpectedResultException {
    Object v = executeGeneric(frame);
    if (v instanceof Long l) {
      return l;
    }
    throw new UnexpectedResultException(v);
  }

  public double executeDouble(VirtualFrame frame) throws UnexpectedResultException {
    Object v = executeGeneric(frame);
    if (v instanceof Double d) {
      return d;
    }
    throw new UnexpectedResultException(v);
  }

  public boolean executeBoolean(VirtualFrame frame) throws UnexpectedResultException {
    Object v = executeGeneric(frame);
    if (v instanceof Boolean b) {
      return b;
    }
    throw new UnexpectedResultException(v);
  }

  /** Writes {@code value} into {@code slot}, specializing the slot kind on first write. */
  public static void writeSlot(VirtualFrame frame, int slot, Object value) {
    FrameDescriptor fd = frame.getFrameDescriptor();
    FrameSlotKind kind = fd.getSlotKind(slot);
    if (kind == FrameSlotKind.Long && value instanceof Long l) {
      frame.setLong(slot, l);
      return;
    }
    if (kind == FrameSlotKind.Object) {
      frame.setObject(slot, value);
      return;
    }
    if (kind == FrameSlotKind.Double && value instanceof Double d) {
      frame.setDouble(slot, d);
      return;
    }
    if (kind == FrameSlotKind.Boolean && value instanceof Boolean b) {
      frame.setBoolean(slot, b);
      return;
    }
    writeSlotSlow(frame, fd, slot, kind, value);
  }

  /** Writes an unboxed {@code long} into {@code slot}. */
  public static void writeLongSlot(VirtualFrame frame, int slot, long value) {
    FrameDescriptor fd = frame.getFrameDescriptor();
    FrameSlotKind kind = fd.getSlotKind(slot);
    if (kind == FrameSlotKind.Long) {
      frame.setLong(slot, value);
      return;
    }
    if (kind == FrameSlotKind.Object) {
      frame.setObject(slot, value);
      return;
    }
    writeSlotSlow(frame, fd, slot, kind, value);
  }

  private static void writeSlotSlow(
      VirtualFrame frame, FrameDescriptor fd, int slot, FrameSlotKind kind, Object value) {
    CompilerDirectives.transferToInterpreterAndInvalidate();
    if (kind == FrameSlotKind.Illegal) {
      if (value instanceof Long l) {
        fd.setSlotKind(slot, FrameSlotKind.Long);
        frame.setLong(slot, l);
        return;
      }
      if (value instanceof Double d) {
        fd.setSlotKind(slot, FrameSlotKind.Double);
        frame.setDouble(slot, d);
        return;
      }
      if (value instanceof Boolean b) {
        fd.setSlotKind(slot, FrameSlotKind.Boolean);
        frame.setBoolean(slot, b);
        return;
      }
    }
    fd.setSlotKind(slot, FrameSlotKind.Object);
    frame.setObject(slot, value);
  }
}

package pl.matsuo.elm.runtime;

import java.util.Arrays;

/**
 * An immutable Elm {@code Array} backed by a persistent 32-way branching trie (with a flat tail
 * optimization for small arrays {@code <= 32}). {@link #get} and {@link #set} are O(log32 N), and
 * {@link #push} is amortized O(1) copying at most a 32-element tail chunk.
 */
public final class ElmArray {

  private static final int BITS = 5;
  private static final int WIDTH = 1 << BITS; // 32
  private static final int MASK = WIDTH - 1;
  private static final Object[] EMPTY_ARR = new Object[0];

  public static final ElmArray EMPTY = new ElmArray(0, BITS, EMPTY_ARR, EMPTY_ARR);

  private final int length;
  private final int shift;
  private final Object[] root;
  private final Object[] tail;

  private ElmArray(int length, int shift, Object[] root, Object[] tail) {
    this.length = length;
    this.shift = shift;
    this.root = root;
    this.tail = tail;
  }

  /** Builds a persistent {@code ElmArray} from a flat Java array. */
  public ElmArray(Object[] source) {
    int n = source.length;
    if (n == 0) {
      this.length = 0;
      this.shift = BITS;
      this.root = EMPTY_ARR;
      this.tail = EMPTY_ARR;
      return;
    }
    if (n <= WIDTH) {
      this.length = n;
      this.shift = BITS;
      this.root = EMPTY_ARR;
      this.tail = source.clone();
      return;
    }
    // Build bottom-up by chunks of 32 in O(N).
    int tailLen = ((n - 1) & MASK) + 1;
    int treeLen = n - tailLen;
    this.tail = Arrays.copyOfRange(source, treeLen, n);
    int leafCount = treeLen >>> BITS;
    Object[][] level = new Object[leafCount][];
    for (int i = 0; i < leafCount; i++) {
      level[i] = Arrays.copyOfRange(source, i << BITS, (i + 1) << BITS);
    }
    int sh = BITS;
    Object[] curLevel = level;
    while (curLevel.length > WIDTH) {
      int parentCount = (curLevel.length + MASK) >>> BITS;
      Object[] next = new Object[parentCount];
      for (int i = 0; i < parentCount; i++) {
        int from = i << BITS;
        int to = Math.min(from + WIDTH, curLevel.length);
        Object[] node = new Object[WIDTH];
        System.arraycopy(curLevel, from, node, 0, to - from);
        next[i] = node;
      }
      curLevel = next;
      sh += BITS;
    }
    Object[] r = new Object[WIDTH];
    System.arraycopy(curLevel, 0, r, 0, curLevel.length);
    this.length = n;
    this.shift = sh;
    this.root = r;
  }

  private int tailOffset() {
    return length < WIDTH ? 0 : ((length - 1) >>> BITS) << BITS;
  }

  public int length() {
    return length;
  }

  public Object get(int i) {
    if (i < 0 || i >= length) {
      throw new IndexOutOfBoundsException(i);
    }
    if (i >= tailOffset()) {
      return tail[i & MASK];
    }
    Object[] node = root;
    for (int level = shift; level > 0; level -= BITS) {
      node = (Object[]) node[(i >>> level) & MASK];
    }
    return node[i & MASK];
  }

  public ElmArray set(int i, Object value) {
    if (i < 0 || i >= length) {
      return this;
    }
    if (i >= tailOffset()) {
      Object[] newTail = tail.clone();
      newTail[i & MASK] = value;
      return new ElmArray(length, shift, root, newTail);
    }
    return new ElmArray(length, shift, setInTree(shift, root, i, value), tail);
  }

  private static Object[] setInTree(int level, Object[] node, int i, Object value) {
    Object[] copy = node.clone();
    if (level == 0) {
      copy[i & MASK] = value;
    } else {
      int sub = (i >>> level) & MASK;
      copy[sub] = setInTree(level - BITS, (Object[]) node[sub], i, value);
    }
    return copy;
  }

  public ElmArray push(Object value) {
    int tailLen = length - tailOffset();
    if (tailLen < WIDTH) {
      Object[] newTail = Arrays.copyOf(tail, tailLen + 1);
      newTail[tailLen] = value;
      return new ElmArray(length + 1, shift, root, newTail);
    }
    // Tail is full (32 elements): insert it into the trie and start a 1-element tail.
    Object[] newRoot;
    int newShift = shift;
    if ((length >>> BITS) > (1 << shift)) {
      newRoot = new Object[WIDTH];
      newRoot[0] = root;
      newRoot[1] = newPath(shift, tail);
      newShift += BITS;
    } else {
      newRoot = pushTail(shift, root, tail);
    }
    return new ElmArray(length + 1, newShift, newRoot, new Object[] {value});
  }

  private Object[] pushTail(int level, Object[] parent, Object[] tailNode) {
    int sub = ((length - 1) >>> level) & MASK;
    Object[] copy = parent.length == WIDTH ? parent.clone() : new Object[WIDTH];
    if (level == BITS) {
      copy[sub] = tailNode;
    } else {
      Object child = copy[sub];
      copy[sub] =
          child != null
              ? pushTail(level - BITS, (Object[]) child, tailNode)
              : newPath(level - BITS, tailNode);
    }
    return copy;
  }

  private static Object[] newPath(int level, Object[] leaf) {
    if (level == 0) return leaf;
    Object[] node = new Object[WIDTH];
    node[0] = newPath(level - BITS, leaf);
    return node;
  }

  /** Materializes all elements into a flat {@code Object[]} (used by {@code Show} and bulk ops). */
  public Object[] items() {
    if (length == 0) return EMPTY_ARR;
    if (root == EMPTY_ARR) return tail;
    Object[] out = new Object[length];
    int[] pos = {0};
    int treeLen = tailOffset();
    copyTree(root, shift, treeLen, out, pos);
    System.arraycopy(tail, 0, out, treeLen, length - treeLen);
    return out;
  }

  private static void copyTree(Object[] node, int level, int limit, Object[] out, int[] pos) {
    if (pos[0] >= limit || node == null) return;
    if (level == 0) {
      int count = Math.min(node.length, limit - pos[0]);
      System.arraycopy(node, 0, out, pos[0], count);
      pos[0] += count;
    } else {
      for (int i = 0; i < node.length && pos[0] < limit; i++) {
        if (node[i] != null) {
          copyTree((Object[]) node[i], level - BITS, limit, out, pos);
        }
      }
    }
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof ElmArray a) || this.length != a.length) return false;
    for (int i = 0; i < length; i++) {
      if (!java.util.Objects.deepEquals(get(i), a.get(i))) return false;
    }
    return true;
  }

  @Override
  public int hashCode() {
    return Arrays.deepHashCode(items());
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder("Array.fromList [");
    for (int i = 0; i < length; i++) {
      if (i > 0) sb.append(',');
      sb.append(get(i));
    }
    return sb.append(']').toString();
  }
}

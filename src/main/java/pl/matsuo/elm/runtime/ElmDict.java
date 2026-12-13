package pl.matsuo.elm.runtime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;

/**
 * An immutable Elm {@code Dict} backed by a persistent AVL tree ordered by Elm's structural
 * comparator. {@link #insert} and {@link #remove} are O(log N) with structural sharing; bulk
 * operations ({@link #map}, {@link #filter}, {@link #union}, {@link #intersect}, {@link #diff}) run
 * in linear O(N) / O(N + M) without copying or re-sorting.
 */
public final class ElmDict {

  /** Immutable AVL tree node with cached height and subtree size. */
  public static final class Node {
    public final Object key;
    public final Object value;
    public final Node left;
    public final Node right;
    final int height;
    final int size;

    Node(Object key, Object value, Node left, Node right) {
      this.key = key;
      this.value = value;
      this.left = left;
      this.right = right;
      int lh = left == null ? 0 : left.height;
      int rh = right == null ? 0 : right.height;
      this.height = (lh > rh ? lh : rh) + 1;
      this.size = 1 + (left == null ? 0 : left.size) + (right == null ? 0 : right.size);
    }
  }

  private final Node root;
  private final Comparator<Object> comparator;

  private ElmDict(Node root, Comparator<Object> comparator) {
    this.root = root;
    this.comparator = comparator;
  }

  public static ElmDict empty(Comparator<Object> comparator) {
    return new ElmDict(null, comparator);
  }

  /** Builds a balanced persistent {@code ElmDict} from an already-sorted {@link TreeMap}. */
  public static ElmDict fromOwned(TreeMap<Object, Object> owned, Comparator<Object> comparator) {
    int n = owned.size();
    if (n == 0) {
      return empty(comparator);
    }
    Object[] ks = new Object[n];
    Object[] vs = new Object[n];
    int idx = 0;
    for (Map.Entry<Object, Object> e : owned.entrySet()) {
      ks[idx] = e.getKey();
      vs[idx] = e.getValue();
      idx++;
    }
    return new ElmDict(buildBalanced(ks, vs, 0, n), comparator);
  }

  /** Builds a balanced persistent {@code ElmDict} from parallel sorted arrays in O(N). */
  public static ElmDict fromSorted(Object[] ks, Object[] vs, int len, Comparator<Object> comparator) {
    return new ElmDict(len == 0 ? null : buildBalanced(ks, vs, 0, len), comparator);
  }

  private static Node buildBalanced(Object[] ks, Object[] vs, int lo, int hi) {
    if (lo >= hi) return null;
    int mid = (lo + hi) >>> 1;
    return new Node(ks[mid], vs[mid], buildBalanced(ks, vs, lo, mid), buildBalanced(ks, vs, mid + 1, hi));
  }

  private static int h(Node n) {
    return n == null ? 0 : n.height;
  }

  private static Node rotRight(Node y) {
    Node x = y.left;
    return new Node(x.key, x.value, x.left, new Node(y.key, y.value, x.right, y.right));
  }

  private static Node rotLeft(Node x) {
    Node y = x.right;
    return new Node(y.key, y.value, new Node(x.key, x.value, x.left, y.left), y.right);
  }

  private static Node balance(Object k, Object v, Node l, Node r) {
    int bf = h(l) - h(r);
    if (bf > 1) {
      if (h(l.left) >= h(l.right)) {
        return new Node(l.key, l.value, l.left, new Node(k, v, l.right, r));
      }
      Node lr = l.right;
      return new Node(lr.key, lr.value, new Node(l.key, l.value, l.left, lr.left), new Node(k, v, lr.right, r));
    }
    if (bf < -1) {
      if (h(r.right) >= h(r.left)) {
        return new Node(r.key, r.value, new Node(k, v, l, r.left), r.right);
      }
      Node rl = r.left;
      return new Node(rl.key, rl.value, new Node(k, v, l, rl.left), new Node(r.key, r.value, rl.right, r.right));
    }
    return new Node(k, v, l, r);
  }

  private static Node insertNode(Node n, Object k, Object v, Comparator<Object> cmp) {
    if (n == null) {
      return new Node(k, v, null, null);
    }
    int c = cmp.compare(k, n.key);
    if (c < 0) {
      return balance(n.key, n.value, insertNode(n.left, k, v, cmp), n.right);
    }
    if (c > 0) {
      return balance(n.key, n.value, n.left, insertNode(n.right, k, v, cmp));
    }
    return new Node(k, v, n.left, n.right);
  }

  private static Node minNode(Node n) {
    while (n.left != null) n = n.left;
    return n;
  }

  private static Node removeMin(Node n) {
    if (n.left == null) return n.right;
    return balance(n.key, n.value, removeMin(n.left), n.right);
  }

  private static Node removeNode(Node n, Object k, Comparator<Object> cmp) {
    if (n == null) return null;
    int c = cmp.compare(k, n.key);
    if (c < 0) {
      Node nl = removeNode(n.left, k, cmp);
      return nl == n.left ? n : balance(n.key, n.value, nl, n.right);
    }
    if (c > 0) {
      Node nr = removeNode(n.right, k, cmp);
      return nr == n.right ? n : balance(n.key, n.value, n.left, nr);
    }
    if (n.left == null) return n.right;
    if (n.right == null) return n.left;
    Node succ = minNode(n.right);
    return balance(succ.key, succ.value, n.left, removeMin(n.right));
  }

  public ElmDict insert(Object key, Object value) {
    return new ElmDict(insertNode(root, key, value, comparator), comparator);
  }

  public ElmDict remove(Object key) {
    Node next = removeNode(root, key, comparator);
    return next == root ? this : new ElmDict(next, comparator);
  }

  public boolean member(Object key) {
    Node cur = root;
    while (cur != null) {
      int c = comparator.compare(key, cur.key);
      if (c < 0) cur = cur.left;
      else if (c > 0) cur = cur.right;
      else return true;
    }
    return false;
  }

  /** Returns the value for {@code key}, or {@code null} if absent (callers wrap as Maybe). */
  public Object getOrNull(Object key) {
    Node cur = root;
    while (cur != null) {
      int c = comparator.compare(key, cur.key);
      if (c < 0) cur = cur.left;
      else if (c > 0) cur = cur.right;
      else return cur.value;
    }
    return null;
  }

  public int size() {
    return root == null ? 0 : root.size;
  }

  /** Structure-preserving O(N) map over values (zero comparisons, zero rebalancing). */
  public ElmDict mapValues(BiFunction<Object, Object, Object> f) {
    return root == null ? this : new ElmDict(mapNode(root, f), comparator);
  }

  private static Node mapNode(Node n, BiFunction<Object, Object, Object> f) {
    if (n == null) return null;
    Node l = mapNode(n.left, f);
    Object nv = f.apply(n.key, n.value);
    Node r = mapNode(n.right, f);
    return new Node(n.key, nv, l, r);
  }

  /** O(N) filter building a balanced persistent tree from surviving entries. */
  public ElmDict filterEntries(BiPredicate<Object, Object> pred) {
    int n = size();
    if (n == 0) return this;
    Object[] ks = new Object[n];
    Object[] vs = new Object[n];
    int[] count = {0};
    forEachInOrder(root, (k, v) -> {
      if (pred.test(k, v)) {
        int i = count[0]++;
        ks[i] = k;
        vs[i] = v;
      }
    });
    return fromSorted(ks, vs, count[0], comparator);
  }

  /** O(N) partition returning {@code {matching, nonMatching}}. */
  public ElmDict[] partitionEntries(BiPredicate<Object, Object> pred) {
    int n = size();
    if (n == 0) return new ElmDict[] {this, this};
    Object[] yks = new Object[n], yvs = new Object[n];
    Object[] nks = new Object[n], nvs = new Object[n];
    int[] yc = {0}, nc = {0};
    forEachInOrder(root, (k, v) -> {
      if (pred.test(k, v)) {
        int i = yc[0]++;
        yks[i] = k;
        yvs[i] = v;
      } else {
        int i = nc[0]++;
        nks[i] = k;
        nvs[i] = v;
      }
    });
    return new ElmDict[] {
      fromSorted(yks, yvs, yc[0], comparator),
      fromSorted(nks, nvs, nc[0], comparator)
    };
  }

  /** O(N) ascending in-order traversal. */
  public void forEach(BiConsumer<Object, Object> consumer) {
    forEachInOrder(root, consumer);
  }

  private static void forEachInOrder(Node n, BiConsumer<Object, Object> consumer) {
    if (n == null) return;
    forEachInOrder(n.left, consumer);
    consumer.accept(n.key, n.value);
    forEachInOrder(n.right, consumer);
  }

  /** O(N) descending in-order traversal (used by {@code foldr}, {@code keys}, {@code values}, {@code toList}). */
  public void forEachReverse(BiConsumer<Object, Object> consumer) {
    forEachRev(root, consumer);
  }

  private static void forEachRev(Node n, BiConsumer<Object, Object> consumer) {
    if (n == null) return;
    forEachRev(n.right, consumer);
    consumer.accept(n.key, n.value);
    forEachRev(n.left, consumer);
  }

  /** Fills parallel sorted key/value arrays in ascending order; returns entry count. */
  public int toSortedArrays(Object[] ks, Object[] vs) {
    int[] idx = {0};
    fillArrays(root, ks, vs, idx);
    return idx[0];
  }

  private static void fillArrays(Node n, Object[] ks, Object[] vs, int[] idx) {
    if (n == null) return;
    fillArrays(n.left, ks, vs, idx);
    int i = idx[0]++;
    ks[i] = n.key;
    vs[i] = n.value;
    fillArrays(n.right, ks, vs, idx);
  }

  /** Left-biased O(N + M) two-pointer merge union. */
  public ElmDict unionWith(ElmDict other) {
    int n = this.size(), m = other.size();
    if (n == 0) return other;
    if (m == 0) return this;
    Object[] lk = new Object[n], lv = new Object[n];
    Object[] rk = new Object[m], rv = new Object[m];
    toSortedArrays(lk, lv);
    other.toSortedArrays(rk, rv);
    Object[] ok = new Object[n + m], ov = new Object[n + m];
    int i = 0, j = 0, k = 0;
    while (i < n && j < m) {
      int c = comparator.compare(lk[i], rk[j]);
      if (c < 0) { ok[k] = lk[i]; ov[k] = lv[i]; i++; k++; }
      else if (c > 0) { ok[k] = rk[j]; ov[k] = rv[j]; j++; k++; }
      else { ok[k] = lk[i]; ov[k] = lv[i]; i++; j++; k++; }
    }
    while (i < n) { ok[k] = lk[i]; ov[k] = lv[i]; i++; k++; }
    while (j < m) { ok[k] = rk[j]; ov[k] = rv[j]; j++; k++; }
    return fromSorted(ok, ov, k, comparator);
  }

  /** O(N + M) two-pointer intersection keeping values from {@code this}. */
  public ElmDict intersectWith(ElmDict other) {
    int n = this.size(), m = other.size();
    if (n == 0 || m == 0) return empty(comparator);
    Object[] lk = new Object[n], lv = new Object[n];
    Object[] rk = new Object[m], rv = new Object[m];
    toSortedArrays(lk, lv);
    other.toSortedArrays(rk, rv);
    int cap = Math.min(n, m);
    Object[] ok = new Object[cap], ov = new Object[cap];
    int i = 0, j = 0, k = 0;
    while (i < n && j < m) {
      int c = comparator.compare(lk[i], rk[j]);
      if (c < 0) i++;
      else if (c > 0) j++;
      else { ok[k] = lk[i]; ov[k] = lv[i]; i++; j++; k++; }
    }
    return fromSorted(ok, ov, k, comparator);
  }

  /** O(N + M) two-pointer difference keeping entries in {@code this} absent from {@code other}. */
  public ElmDict diffWith(ElmDict other) {
    int n = this.size(), m = other.size();
    if (n == 0 || m == 0) return this;
    Object[] lk = new Object[n], lv = new Object[n];
    Object[] rk = new Object[m], rv = new Object[m];
    toSortedArrays(lk, lv);
    other.toSortedArrays(rk, rv);
    Object[] ok = new Object[n], ov = new Object[n];
    int i = 0, j = 0, k = 0;
    while (i < n && j < m) {
      int c = comparator.compare(lk[i], rk[j]);
      if (c < 0) { ok[k] = lk[i]; ov[k] = lv[i]; i++; k++; }
      else if (c > 0) j++;
      else { i++; j++; }
    }
    while (i < n) { ok[k] = lk[i]; ov[k] = lv[i]; i++; k++; }
    return fromSorted(ok, ov, k, comparator);
  }

  /** Ordered map view (in ascending key order) for {@code Show}, equality, and interop. */
  public Map<Object, Object> entries() {
    LinkedHashMap<Object, Object> m = new LinkedHashMap<>(size() * 2);
    forEach(m::put);
    return m;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof ElmDict d) || this.size() != d.size()) return false;
    int n = this.size();
    if (n == 0) return true;
    Object[] lk = new Object[n], lv = new Object[n];
    Object[] rk = new Object[n], rv = new Object[n];
    toSortedArrays(lk, lv);
    d.toSortedArrays(rk, rv);
    for (int i = 0; i < n; i++) {
      if (!Objects.equals(lk[i], rk[i]) || !Objects.equals(lv[i], rv[i])) return false;
    }
    return true;
  }

  @Override
  public int hashCode() {
    int[] h = {0};
    forEach((k, v) -> h[0] += Objects.hashCode(k) ^ Objects.hashCode(v));
    return h[0];
  }

  @Override
  public String toString() {
    List<String> parts = new ArrayList<>(size());
    forEach((k, v) -> parts.add("(" + k + "," + v + ")"));
    return "Dict.fromList [" + String.join(",", parts) + "]";
  }
}

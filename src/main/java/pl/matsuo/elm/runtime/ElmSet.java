package pl.matsuo.elm.runtime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * An immutable Elm {@code Set} backed by a persistent AVL tree ordered by Elm's structural
 * comparator. {@link #insert} and {@link #remove} are O(log N) with structural sharing; {@link
 * #unionWith}, {@link #intersectWith}, and {@link #diffWith} run in O(N + M) two-pointer merge.
 */
public final class ElmSet {

  private static final class Node {
    final Object key;
    final Node left;
    final Node right;
    final int height;
    final int size;

    Node(Object key, Node left, Node right) {
      this.key = key;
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

  private ElmSet(Node root, Comparator<Object> comparator) {
    this.root = root;
    this.comparator = comparator;
  }

  public static ElmSet empty(Comparator<Object> comparator) {
    return new ElmSet(null, comparator);
  }

  public static ElmSet fromOwned(TreeSet<Object> owned, Comparator<Object> comparator) {
    int n = owned.size();
    if (n == 0) return empty(comparator);
    Object[] ks = owned.toArray();
    return new ElmSet(buildBalanced(ks, 0, n), comparator);
  }

  public static ElmSet fromSorted(Object[] ks, int len, Comparator<Object> comparator) {
    return new ElmSet(len == 0 ? null : buildBalanced(ks, 0, len), comparator);
  }

  private static Node buildBalanced(Object[] ks, int lo, int hi) {
    if (lo >= hi) return null;
    int mid = (lo + hi) >>> 1;
    return new Node(ks[mid], buildBalanced(ks, lo, mid), buildBalanced(ks, mid + 1, hi));
  }

  private static int h(Node n) {
    return n == null ? 0 : n.height;
  }

  private static Node balance(Object k, Node l, Node r) {
    int bf = h(l) - h(r);
    if (bf > 1) {
      if (h(l.left) >= h(l.right)) {
        return new Node(l.key, l.left, new Node(k, l.right, r));
      }
      Node lr = l.right;
      return new Node(lr.key, new Node(l.key, l.left, lr.left), new Node(k, lr.right, r));
    }
    if (bf < -1) {
      if (h(r.right) >= h(r.left)) {
        return new Node(r.key, new Node(k, l, r.left), r.right);
      }
      Node rl = r.left;
      return new Node(rl.key, new Node(k, l, rl.left), new Node(r.key, rl.right, r.right));
    }
    return new Node(k, l, r);
  }

  private static Node insertNode(Node n, Object k, Comparator<Object> cmp) {
    if (n == null) return new Node(k, null, null);
    int c = cmp.compare(k, n.key);
    if (c < 0) {
      Node nl = insertNode(n.left, k, cmp);
      return nl == n.left ? n : balance(n.key, nl, n.right);
    }
    if (c > 0) {
      Node nr = insertNode(n.right, k, cmp);
      return nr == n.right ? n : balance(n.key, n.left, nr);
    }
    return n; // already present
  }

  private static Node minNode(Node n) {
    while (n.left != null) n = n.left;
    return n;
  }

  private static Node removeMin(Node n) {
    if (n.left == null) return n.right;
    return balance(n.key, removeMin(n.left), n.right);
  }

  private static Node removeNode(Node n, Object k, Comparator<Object> cmp) {
    if (n == null) return null;
    int c = cmp.compare(k, n.key);
    if (c < 0) {
      Node nl = removeNode(n.left, k, cmp);
      return nl == n.left ? n : balance(n.key, nl, n.right);
    }
    if (c > 0) {
      Node nr = removeNode(n.right, k, cmp);
      return nr == n.right ? n : balance(n.key, n.left, nr);
    }
    if (n.left == null) return n.right;
    if (n.right == null) return n.left;
    Node succ = minNode(n.right);
    return balance(succ.key, n.left, removeMin(n.right));
  }

  public ElmSet insert(Object value) {
    Node next = insertNode(root, value, comparator);
    return next == root ? this : new ElmSet(next, comparator);
  }

  public ElmSet remove(Object value) {
    Node next = removeNode(root, value, comparator);
    return next == root ? this : new ElmSet(next, comparator);
  }

  public boolean member(Object value) {
    Node cur = root;
    while (cur != null) {
      int c = comparator.compare(value, cur.key);
      if (c < 0) cur = cur.left;
      else if (c > 0) cur = cur.right;
      else return true;
    }
    return false;
  }

  public int size() {
    return root == null ? 0 : root.size;
  }

  public void forEach(Consumer<Object> consumer) {
    forEachInOrder(root, consumer);
  }

  private static void forEachInOrder(Node n, Consumer<Object> consumer) {
    if (n == null) return;
    forEachInOrder(n.left, consumer);
    consumer.accept(n.key);
    forEachInOrder(n.right, consumer);
  }

  public void forEachReverse(Consumer<Object> consumer) {
    forEachRev(root, consumer);
  }

  private static void forEachRev(Node n, Consumer<Object> consumer) {
    if (n == null) return;
    forEachRev(n.right, consumer);
    consumer.accept(n.key);
    forEachRev(n.left, consumer);
  }

  public int toSortedArray(Object[] out) {
    int[] idx = {0};
    fillArray(root, out, idx);
    return idx[0];
  }

  private static void fillArray(Node n, Object[] out, int[] idx) {
    if (n == null) return;
    fillArray(n.left, out, idx);
    out[idx[0]++] = n.key;
    fillArray(n.right, out, idx);
  }

  public ElmSet filterElements(Predicate<Object> pred) {
    int n = size();
    if (n == 0) return this;
    Object[] out = new Object[n];
    int[] count = {0};
    forEach(x -> { if (pred.test(x)) out[count[0]++] = x; });
    return fromSorted(out, count[0], comparator);
  }

  public ElmSet[] partitionElements(Predicate<Object> pred) {
    int n = size();
    if (n == 0) return new ElmSet[] {this, this};
    Object[] yes = new Object[n], no = new Object[n];
    int[] yc = {0}, nc = {0};
    forEach(x -> {
      if (pred.test(x)) yes[yc[0]++] = x;
      else no[nc[0]++] = x;
    });
    return new ElmSet[] {fromSorted(yes, yc[0], comparator), fromSorted(no, nc[0], comparator)};
  }

  public ElmSet unionWith(ElmSet other) {
    int n = this.size(), m = other.size();
    if (n == 0) return other;
    if (m == 0) return this;
    Object[] l = new Object[n], r = new Object[m];
    toSortedArray(l);
    other.toSortedArray(r);
    Object[] out = new Object[n + m];
    int i = 0, j = 0, k = 0;
    while (i < n && j < m) {
      int c = comparator.compare(l[i], r[j]);
      if (c < 0) out[k++] = l[i++];
      else if (c > 0) out[k++] = r[j++];
      else { out[k++] = l[i++]; j++; }
    }
    while (i < n) out[k++] = l[i++];
    while (j < m) out[k++] = r[j++];
    return fromSorted(out, k, comparator);
  }

  public ElmSet intersectWith(ElmSet other) {
    int n = this.size(), m = other.size();
    if (n == 0 || m == 0) return empty(comparator);
    Object[] l = new Object[n], r = new Object[m];
    toSortedArray(l);
    other.toSortedArray(r);
    Object[] out = new Object[Math.min(n, m)];
    int i = 0, j = 0, k = 0;
    while (i < n && j < m) {
      int c = comparator.compare(l[i], r[j]);
      if (c < 0) i++;
      else if (c > 0) j++;
      else { out[k++] = l[i++]; j++; }
    }
    return fromSorted(out, k, comparator);
  }

  public ElmSet diffWith(ElmSet other) {
    int n = this.size(), m = other.size();
    if (n == 0 || m == 0) return this;
    Object[] l = new Object[n], r = new Object[m];
    toSortedArray(l);
    other.toSortedArray(r);
    Object[] out = new Object[n];
    int i = 0, j = 0, k = 0;
    while (i < n && j < m) {
      int c = comparator.compare(l[i], r[j]);
      if (c < 0) out[k++] = l[i++];
      else if (c > 0) j++;
      else { i++; j++; }
    }
    while (i < n) out[k++] = l[i++];
    return fromSorted(out, k, comparator);
  }

  public Set<Object> elements() {
    LinkedHashSet<Object> s = new LinkedHashSet<>(size() * 2);
    forEach(s::add);
    return s;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (!(o instanceof ElmSet s) || this.size() != s.size()) return false;
    int n = this.size();
    if (n == 0) return true;
    Object[] l = new Object[n], r = new Object[n];
    toSortedArray(l);
    s.toSortedArray(r);
    for (int i = 0; i < n; i++) {
      if (!Objects.equals(l[i], r[i])) return false;
    }
    return true;
  }

  @Override
  public int hashCode() {
    int[] h = {0};
    forEach(x -> h[0] += Objects.hashCode(x));
    return h[0];
  }

  @Override
  public String toString() {
    List<String> parts = new ArrayList<>(size());
    forEach(x -> parts.add(String.valueOf(x)));
    return "Set.fromList [" + String.join(",", parts) + "]";
  }
}

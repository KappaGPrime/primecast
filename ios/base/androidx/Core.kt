package androidx.core.graphics
data class Insets(val left: Int, val top: Int, val right: Int, val bottom: Int) { companion object { val NONE = Insets(0, 0, 0, 0); fun of(l: Int, t: Int, r: Int, b: Int) = Insets(l, t, r, b); fun max(a: Insets, b: Insets) = Insets(maxOf(a.left, b.left), maxOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) } }

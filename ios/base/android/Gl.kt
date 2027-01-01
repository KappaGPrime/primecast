package android.opengl

import pb.ponte.motore

// Solo le chiamate OpenGL che usa l'app (immagini in un rettangolo, con trasparenza), girate al motore grafico dell'iPhone
object GLES20 {
    const val GL_TEXTURE_2D = 0x0DE1; const val GL_TEXTURE0 = 0x84C0; const val GL_TEXTURE_MIN_FILTER = 0x2801; const val GL_TEXTURE_MAG_FILTER = 0x2800; const val GL_TEXTURE_WRAP_S = 0x2802; const val GL_TEXTURE_WRAP_T = 0x2803; const val GL_LINEAR = 0x2601; const val GL_CLAMP_TO_EDGE = 0x812F; const val GL_BLEND = 0x0BE2; const val GL_ONE = 1; const val GL_SRC_ALPHA = 0x302; const val GL_ONE_MINUS_SRC_ALPHA = 0x0303; const val GL_FLOAT = 0x1406; const val GL_TRIANGLE_STRIP = 5; const val GL_VERTEX_SHADER = 0x8B31; const val GL_FRAGMENT_SHADER = 0x8B30; const val GL_COLOR_BUFFER_BIT = 0x4000; const val GL_SCISSOR_TEST = 0x0C11
    internal val immagini = HashMap<Int, Any?>(); private var prossima = 1; internal var legata = 0
    private var vx = 0; private var vy = 0; private var vw = 0; private var vh = 0; private var alfa = 1f; private var mat: FloatArray? = null; private var uv: java.nio.FloatBuffer? = null; private val nomi = ArrayList<String>()
    private fun nome(s: String): Int { var i = nomi.indexOf(s); if (i < 0) { i = nomi.size; nomi.add(s) }; return i }
    fun glGenTextures(n: Int, a: IntArray, o: Int) { for (i in 0 until n) { a[o + i] = prossima; immagini[prossima++] = null } }
    fun glDeleteTextures(n: Int, a: IntArray, o: Int) { for (i in 0 until n) immagini.remove(a[o + i])?.let { motore?.quadri?.libera(it) } }
    fun glBindTexture(t: Int, i: Int) { legata = i }
    fun cambia(i: Int, t: Any): Any? { val v = immagini[i]; immagini[i] = t; return v }
    fun glScissor(a: Int, b: Int, c: Int, d: Int) {}
    fun glActiveTexture(i: Int) {}; fun glTexParameteri(a: Int, b: Int, c: Int) {}; fun glEnable(i: Int) {}; fun glDisable(i: Int) {}; fun glBlendFunc(a: Int, b: Int) {}
    fun glUseProgram(p: Int) { mat = null; alfa = 1f }
    fun glViewport(x: Int, y: Int, w: Int, h: Int) { vx = x; vy = y; vw = w; vh = h }
    fun glGetUniformLocation(p: Int, n: String) = nome(n)
    fun glGetAttribLocation(p: Int, n: String) = nome(n)
    fun glUniform1f(l: Int, v: Float) { if (nomi[l] == "uAlpha") alfa = v }
    fun glUniform1i(l: Int, v: Int) {}
    fun glUniformMatrix4fv(l: Int, n: Int, t: Boolean, m: FloatArray, o: Int) { mat = m.copyOfRange(o, o + 16) }
    fun glEnableVertexAttribArray(i: Int) {}; fun glDisableVertexAttribArray(i: Int) {}
    fun glVertexAttribPointer(l: Int, n: Int, t: Int, norm: Boolean, passo: Int, b: java.nio.Buffer) { if (nomi[l] == "aTexCoord") uv = b as java.nio.FloatBuffer }
    fun glDrawArrays(m: Int, a: Int, n: Int) { val t = immagini[legata] ?: return; val b = uv ?: return; val u = FloatArray(8) { b.get(it) }; val k = mat; if (k != null) for (i in 0 until 4) { val x = u[i * 2]; val y = u[i * 2 + 1]; u[i * 2] = k[0] * x + k[4] * y + k[12]; u[i * 2 + 1] = k[1] * x + k[5] * y + k[13] }; motore?.quadri?.disegna(t, vx, vy, vw, vh, u, alfa) }
    fun glCreateShader(t: Int) = 1; fun glShaderSource(s: Int, c: String) {}; fun glCompileShader(s: Int) {}; fun glCreateProgram(): Int = 1; fun glAttachShader(p: Int, s: Int) {}; fun glLinkProgram(p: Int) {}; fun glDeleteProgram(p: Int) {}; fun glDeleteShader(p: Int) {}; fun glClearColor(a: Float, b: Float, c: Float, d: Float) {}; fun glClear(i: Int) {}; fun glFinish() {}; fun glGetShaderInfoLog(s: Int) = ""; fun glGetProgramInfoLog(s: Int) = ""
}
object GLES11Ext { const val GL_TEXTURE_EXTERNAL_OES = 0x8D65 }
object GLUtils { fun texImage2D(t: Int, l: Int, b: android.graphics.Bitmap, x: Int) { val i = GLES20.legata; GLES20.immagini[i] = motore?.quadri?.carica(GLES20.immagini[i], b) } }

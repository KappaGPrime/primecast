package android.graphics
// Immagine di una pagina web nascosta, usata come fonte nella diretta: la riempie il motore dell'iPhone
class SurfaceTexture(val tex: Int) { var larga = 0; var alta = 0; var nuova: ((SurfaceTexture) -> Unit)? = null; fun interface OnFrameAvailableListener { fun onFrameAvailable(s: SurfaceTexture) }
    private var attesa: Any? = null
    fun setDefaultBufferSize(w: Int, h: Int) { larga = w; alta = h }
    fun setOnFrameAvailableListener(l: OnFrameAvailableListener?) { nuova = l?.let { x -> { s -> x.onFrameAvailable(s) } } }
    // immagine pronta (da qualunque filo): si passa al disegno alla prossima lettura
    fun metti(t: Any) { attesa = t; nuova?.invoke(this) }
    fun updateTexImage() { val t = attesa ?: return; attesa = null; val v = android.opengl.GLES20.cambia(tex, t); if (v != null && v !== t) pb.ponte.motore?.quadri?.libera(v) }
    fun getTransformMatrix(m: FloatArray) { for (i in 0 until 16) m[i] = if (i % 5 == 0) 1f else 0f; m[5] = -1f; m[13] = 1f } // le immagini dell'iPhone partono dall'alto
    fun release() { nuova = null } }

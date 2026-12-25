package it.droidian.desktop

import android.app.ActivityManager
import android.content.Context
import android.opengl.GLES20
import android.os.Build
import java.io.File
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig

/**
 * Read-only device probe used to decide which native Linux display/GPU backend
 * can actually work on this Android build. It does not assume root access.
 */
object DeviceGraphicsDiagnostics {
    fun report(context: Context): String {
        val gl = runCatching { readEglRenderer() }
            .getOrElse { "EGL probe failed: ${it.javaClass.simpleName}: ${it.message}" }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val reqGl = am.deviceConfigurationInfo.reqGlEsVersion
        val nodes = sequenceOf("/dev/dri", "/dev/mali0", "/dev/mali", "/dev/kgsl-3d0")
            .map { path ->
                val file = File(path)
                val details = if (file.isDirectory) {
                    file.listFiles()?.joinToString { child ->
                        "${child.name}(r=${child.canRead()},w=${child.canWrite()})"
                    } ?: "empty/unreadable"
                } else {
                    "exists=${file.exists()},r=${file.canRead()},w=${file.canWrite()}"
                }
                "$path: $details"
            }.joinToString("\n")
        val abi = Build.SUPPORTED_ABIS.joinToString()
        val selinux = runCatching { File("/proc/self/attr/current").readText().trim() }
            .getOrDefault("unavailable")
        return """
            DROIDIAN DEVICE GRAPHICS REPORT
            Manufacturer: ${Build.MANUFACTURER}
            Model: ${Build.MODEL}
            Device: ${Build.DEVICE}
            Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})
            Build: ${Build.DISPLAY}
            ABI: $abi
            GLES requirement: 0x${reqGl.toString(16)}
            EGL / OpenGL:
            $gl
            Graphics device nodes:
            $nodes
            SELinux domain: $selinux
            Note: node visibility is not proof of usable GPU access; GL_RENDERER is the decisive runtime signal.
        """.trimIndent()
    }

    private fun readEglRenderer(): String {
        val egl = EGL10 = EGLContextEgl()
        val display = egl.eglGetDisplay(EGL10.EGL_DEFAULT_DISPLAY)
        check(display != EGL10.EGL_NO_DISPLAY) { "eglGetDisplay returned EGL_NO_DISPLAY" }
        val version = IntArray(2)
        check(egl.eglInitialize(display, version)) { "eglInitialize failed" }
        try {
            val attrs = intArrayOf(
                EGL10.EGL_RENDERABLE_TYPE, 4,
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(egl.eglChooseConfig(display, attrs, configs, 1, count) && count[0] > 0) {
                "No EGL ES2 config"
            }
            val config = requireNotNull(configs[0])
            val ctxAttrs = intArrayOf(0x3098, 2, EGL10.EGL_NONE)
            val ctx = egl.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT, ctxAttrs)
            check(ctx != EGL10.EGL_NO_CONTEXT) { "eglCreateContext failed: 0x${egl.eglGetError().toString(16)}" }
            try {
                check(egl.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, ctx)) {
                    "eglMakeCurrent failed"
                }
                val vendor = GLES20.glGetString(GLES20.GL_VENDOR)
                val renderer = GLES20.glGetString(GLES20.GL_RENDERER)
                val versionString = GLES20.glGetString(GLES20.GL_VERSION)
                return "EGL ${version[0]}.${version[1]}\nGL_VENDOR=$vendor\nGL_RENDERER=$renderer\nGL_VERSION=$versionString"
            } finally {
                egl.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
                egl.eglDestroyContext(display, ctx)
            }
        } finally {
            egl.eglTerminate(display)
        }
    }

    private fun EGLContextEgl(): EGL10 = EGL10::class.java.let {
        javax.microedition.khronos.egl.EGLContext.getEGL() as EGL10
    }
}

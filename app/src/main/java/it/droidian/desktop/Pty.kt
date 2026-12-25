package it.droidian.desktop

/** JNI-backed pseudo-terminal: spawns PRoot with a real controlling TTY. */
internal object Pty {
    init { System.loadLibrary("pty") }

    external fun spawn(
        path: String,
        argv: Array<String>,
        envp: Array<String>,
        cwd: String,
        rows: Int,
        cols: Int,
        pid: IntArray,
        keep: IntArray
    ): Int

    external fun setWindowSize(fd: Int, rows: Int, cols: Int)
    external fun waitFor(pid: Int): Int
    external fun close(fd: Int)
    external fun fcntlInt(fd: Int, cmd: Int, arg: Int): Int
}

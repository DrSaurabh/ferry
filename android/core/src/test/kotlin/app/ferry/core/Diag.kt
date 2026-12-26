package app.ferry.core

object Diag {
    fun dump(what: String) {
        val r = Runtime.getRuntime()
        val b = StringBuilder("FERRY_NOTE DIAG $what heap=${(r.totalMemory() - r.freeMemory()) shr 20}/${r.maxMemory() shr 20} MB\n")
        for (g in java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) b.append("FERRY_NOTE DIAG gc ${g.name} n=${g.collectionCount} ms=${g.collectionTime}\n")
        val all = Thread.getAllStackTraces()
        b.append("FERRY_NOTE DIAG threads=${all.size}\n")
        for ((t, st) in all) if (t.state != Thread.State.TIMED_WAITING || !t.isDaemon) b.append("FERRY_NOTE DIAG ${t.name} ${t.state} ${st.take(4).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }}\n")
        if (System.getProperty("os.name").startsWith("Windows")) {
            val out = ProcessBuilder("netstat", "-ano", "-p", "TCP").redirectErrorStream(true).start().inputStream.bufferedReader().readLines()
            b.append("FERRY_NOTE DIAG netstat " + out.mapNotNull { it.trim().split(Regex("\\s+")).getOrNull(3) }.groupingBy { it }.eachCount() + "\n")
            b.append(out.filter { "SYN" in it }.take(20).joinToString("") { "FERRY_NOTE DIAG $it\n" })
        }
        print(b)
    }
}

package app.ferry

/** Three pages; the second is named in the list of pages but isn't in the file (CO304). */
object DamagedPdf {
    fun bytes(): ByteArray {
        val out = StringBuilder("%PDF-1.4\n")
        val at = LinkedHashMap<Int, Int>()
        fun obj(n: Int, body: String) { at[n] = out.length; out.append("$n 0 obj\n$body\nendobj\n") }
        fun page(n: Int) {
            val text = "BT /F1 60 Tf 60 500 Td (Page $n) Tj ET"
            obj(10 + n, "<< /Length ${text.length} >>\nstream\n$text\nendstream")
            obj(2 + n, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents ${10 + n} 0 R /Resources << /Font << /F1 6 0 R >> >> >>")
        }
        obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        obj(2, "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>")
        page(1)
        page(3)
        obj(6, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        val xref = out.length
        out.append("xref\n0 14\n0000000000 65535 f \n")
        for (n in 1..13) out.append(at[n]?.let { "%010d 00000 n \n".format(java.util.Locale.ROOT, it) } ?: "0000000000 65535 f \n")
        out.append("trailer\n<< /Size 14 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().toByteArray(Charsets.ISO_8859_1)
    }
}

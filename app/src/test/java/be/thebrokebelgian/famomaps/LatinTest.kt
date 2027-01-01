package be.thebrokebelgian.famomaps

import org.junit.Assert.*
import org.junit.Test

class LatinTest {
    @Test fun thaiseWoorden() {
        val goed = mapOf("บ้าน" to "ban", "หาด" to "hat", "ทราย" to "sai", "รี" to "ri", "ถนน" to "thanon", "ซอย" to "soi", "เกาะ" to "ko", "เต่า" to "tao", "กรุงเทพ" to "krungthep", "สุขุมวิท" to "sukhumwit", "เชียงใหม่" to "chiangmai",
            "วัด" to "wat", "พระ" to "phra", "ตลาด" to "talat", "สะพาน" to "saphan", "โรงเรียน" to "rongrian", "แม่น้ำ" to "maenam", "นคร" to "nakhon", "สนาม" to "sanam", "ศรี" to "si", "สวน" to "suan", "ขนม" to "khanom", "โรงแรม" to "rongraem",
            "ศาลเจ้า" to "sanchao", "กวนอิม" to "kuanim", "เมือง" to "mueang", "ภูเก็ต" to "phuket", "พัทยา" to "phatya", "สมุย" to "samui", "ใหญ่" to "yai", "น้อย" to "noi", "ร้านอาหาร" to "ranahan", "คลอง" to "khlong", "ท่าเรือ" to "tharuea", "เขา" to "khao", "ธรรม" to "tham")
        goed.forEach { (a, b) -> assertEquals(a, b, Thai.word(a)) }
    }
    private class Pb { val o = java.io.ByteArrayOutputStream()
        fun v(x: Int) = apply { var n = x; while (n > 127) { o.write(n and 127 or 128); n = n ushr 7 }; o.write(n) }
        fun b(f: Int, d: ByteArray) = apply { v(f shl 3 or 2); v(d.size); o.write(d) }
        fun s(f: Int, t: String) = b(f, t.toByteArray())
        val bytes: ByteArray get() = o.toByteArray() }
    private fun tags(vararg t: Int) = Pb().also { p -> t.forEach { p.v(it) } }.bytes
    @Test fun tegelMetNamen() {
        // Eén laag met drie lijnen: Thais zonder meer, Japans met een Engelse naam, en gewoon Nederlands.
        val shape = tags(9, 0, 0, 10, 20, 20)
        fun line(t: ByteArray) = Pb().b(2, t).v(3 shl 3).v(2).b(4, shape).bytes
        val layer = Pb().v(15 shl 3).v(2).s(1, "transportation_name").b(2, line(tags(0, 0, 1, 1))).b(2, line(tags(0, 2, 2, 3))).b(2, line(tags(0, 4)))
            .s(3, "name").s(3, "class").s(3, "name:en").apply { listOf("ถนนสุขุมวิท", "primary", "中央通り", "Chuo-dori", "Korte Meer").forEach { b(4, Pb().s(1, it).bytes) } }.v(5 shl 3).v(4096).bytes
        val tile = Pb().b(3, layer).bytes; val new = VectorTile.latin(tile)
        assertEquals(listOf("Thanonsukhumwit", "Chuo-dori", "Korte Meer"), VectorTile.texts(new, "transportation_name", "name").map { it.replace("Thanon Sukhumwit", "Thanonsukhumwit") })
        assertEquals(listOf("ถนนสุขุมวิท", "中央通り"), VectorTile.texts(new, "transportation_name", VectorTile.OWN)); assertEquals(listOf("primary"), VectorTile.texts(new, "transportation_name", "class"))
        assertEquals(3, VectorTile.lines(new, "transportation_name").size); assertEquals(VectorTile.lines(tile, "transportation_name")[0].points.toList(), VectorTile.lines(new, "transportation_name")[0].points.toList())
        val gent = LatinTest::class.java.getResource("/gent-14-8361-5481.pbf")!!.readBytes(); assertSame("bij ons verandert er niets", gent, VectorTile.latin(gent))
    }
    @Test fun enkelAnderSchrift() {
        for (s in listOf("Antwerpen-Noorderdokken", "Île d'Yeu", "Łódź", "東".take(0), "A12", "Zoko Tattoo", "Đà Nẵng", "İstanbul")) { assertFalse(s, Latin.foreign(s)); assertEquals(s, Latin.of(s)) }
        for (s in listOf("บ้านหาดทรายรี", "Площадь", "Ερμού", "東京", "서울", "شارع")) assertTrue(s, Latin.foreign(s))
        assertTrue(Latin.of("บ้านหาดทรายรี").replace(" ", "").equals("banhatsairi", true)); assertTrue(Latin.of("บ้าน").first() == 'B')
        Latin.engine = null; assertEquals("zonder omzetter blijft het zoals het is", "東京", Latin.of("東京"))
        Latin.engine = { t, _ -> if (t == "新宿") "xīn sù" else null }; assertEquals("Xīn Sù", Latin.of("新宿")); Latin.engine = null
    }
}

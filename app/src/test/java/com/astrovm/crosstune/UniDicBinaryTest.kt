package com.astrovm.crosstune

import com.atilika.kuromoji.buffer.TokenInfoBuffer
import com.atilika.kuromoji.trie.DoubleArrayTrie
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class UniDicBinaryTest {
    @Test
    fun aMappedEntryReadsAllOfItsCostsTagsAndFeatures() {
        val records = ByteBuffer.allocate(20 + 2 * 16)
            .putInt(2).putInt(16).putInt(3).putInt(2).putInt(2)
            .putShort(11).putShort(12).putShort(-13).put(21).put(22).putInt(31).putInt(32)
            .putShort(41).putShort(42).putShort(-43).put(51).put(52).putInt(61).putInt(62)
        val framed = ByteBuffer.allocate(4 + records.capacity()).putInt(records.capacity()).put(records.array())
        val original = TokenInfoBuffer(framed.array().inputStream())
        val mapped = MappedEntries(records.apply { rewind() })

        for (entry in 0..1) {
            val expected = original.lookupEntry(entry)
            val actual = mapped.lookupEntry(entry)
            assertArrayEquals(expected.tokenInfos, actual.tokenInfos)
            assertArrayEquals(expected.posInfos, actual.posInfos)
            assertArrayEquals(expected.featureInfos, actual.featureInfos)
        }
    }

    @Test
    fun aMappedTrieDistinguishesCompleteWordsPrefixesAndMisses() {
        val slots = 128
        val end = DoubleArrayTrie.TERMINATING_CHARACTER
        val tails = charArrayOf('i', end, 'l', 'm', end)
        val data = ByteBuffer.allocate(9 + slots * 8 + tails.size * 2).put(1).putInt(slots).putInt(tails.size)
        fun base(at: Int, value: Int) { data.putInt(9 + at * 4, value) }
        fun check(at: Int, value: Int) { data.putInt(9 + (slots + at) * 4, value) }
        // The root has complete words "a", "ab" and "~", plus two paths ending in compressed tails.
        base(98, 3)
        check(3 + end.code, 98)
        base(101, 9)
        check(101, 98)
        check(9 + end.code, 101)
        base(127, 17)
        check(17 + end.code, 127)
        base(105, 100_000_000)
        base(108, 100_000_002)
        tails.forEachIndexed { index, letter -> data.putChar(9 + slots * 8 + index * 2, letter) }

        val trie = MappedTrie(data.apply { rewind() })
        assertEquals(98, trie.lookup("a", 0, 0))
        assertEquals(101, trie.lookup("ab", 98, 1))
        assertEquals(-1, trie.lookup("c", 0, 0))
        assertEquals(127, trie.lookup("~", 0, 0))
        assertEquals(-1, trie.lookup("\u007f", 0, 0))
        assertEquals(105, trie.lookup("hi", 0, 0))
        assertEquals(0, trie.lookup("h", 0, 0))
        assertEquals(108, trie.lookup("klm", 0, 0))
        assertEquals(0, trie.lookup("kl", 0, 0))
        assertEquals(-1, trie.lookup("klx", 0, 0))

        // A slot just beyond the declared base array is absent, even with data in the check array after it.
        val noTail = ByteBuffer.allocate(9 + slots * 8).put(1).putInt(slots).putInt(0)
        noTail.putInt(9 + slots * 4, 19)
        assertEquals(-1, MappedTrie(noTail.apply { rewind() }).lookup("\u007f", 0, 0))
    }
}

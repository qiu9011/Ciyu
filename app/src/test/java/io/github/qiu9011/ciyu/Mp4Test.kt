package io.github.qiu9011.ciyu

import org.junit.Test
import org.junit.Assert.*
import java.nio.ByteBuffer
import java.io.File

class Mp4Test {
    private fun box(type:String,payload:ByteArray)=ByteBuffer.allocate(payload.size+8).apply{
        putInt(payload.size+8);put(type.toByteArray());put(payload)
    }.array()
    @Test fun movesOnlyEmptyArtwork(){
        val file=File.createTempFile("cover",".m4a")
        try{
            val empty=box("covr",byteArrayOf())
            val tagged=box("name",empty)
            fun make(inner:ByteArray)=box("mdat",empty)+box("moov",box("udta",box("meta",ByteArray(4)+inner)))
            file.writeBytes(make(box("ilst",empty+tagged)))
            removeEmptyArtworkBox(file)
            assertArrayEquals(make(box("ilst",tagged)+box("free",byteArrayOf())),file.readBytes())
            val withPicture=make(box("ilst",box("covr",byteArrayOf(1,2,3))+tagged))
            file.writeBytes(withPicture)
            removeEmptyArtworkBox(file)
            assertArrayEquals(withPicture,file.readBytes())
        }finally{file.delete()}
    }
}

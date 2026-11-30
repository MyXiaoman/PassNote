import vault.Signature

fun main() {
    println("作者: ${Signature.AUTHOR}")
    println("为: ${Signature.FOR}")
    println("版本: ${Signature.VERSION}")
    println("交付: ${Signature.DELIVERED}")
    println("署名行: ${Signature.credit()}")
    println("\n=== 彩蛋原文 ===")
    println(Signature.easterEgg())
}

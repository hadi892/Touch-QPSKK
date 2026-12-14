package org.adaptiveqpsk.receiver

data class DvbS2BchParameters(val n:Int,val k:Int,val t:Int,val fieldBits:Int)
data class DvbS2BchResult(val success:Boolean,val informationBits:ByteArray,val correctedErrors:Int,val message:String)

/** Shortened binary BCH decoder for DVB-S2 normal and short FECFRAMEs. */
object DvbS2Bch {
    fun parameters(modcod:Int, shortFrame:Boolean):DvbS2BchParameters? {
        if(modcod !in 1..11) return null
        val i=modcod-1
        if(shortFrame) {
            val k=intArrayOf(3072,5232,6312,7032,9552,10632,11712,12432,13152,14232)
            val n=intArrayOf(3240,5400,6480,7200,9720,10800,11880,12600,13320,14400)
            if(i>=k.size)return null
            return DvbS2BchParameters(n[i],k[i],12,14)
        }
        val k=intArrayOf(16008,21408,25728,32208,38688,43040,48408,51648,53840,57472,58192)
        val n=intArrayOf(16200,21600,25920,32400,38880,43200,48600,51840,54000,57600,58320)
        val t=intArrayOf(12,12,12,12,12,10,12,12,10,8,8)
        return DvbS2BchParameters(n[i],k[i],t[i],16)
    }

    fun decode(input:ByteArray,p:DvbS2BchParameters):DvbS2BchResult {
        if(p.n%8!=0 || p.k%8!=0 || input.size!=p.n/8)
            return DvbS2BchResult(false,ByteArray(0),-1,"BCH codeword length mismatch.")
        val gf=Gf(p.fieldBits,if(p.fieldBits==16)0x1002D else 0x402B)
        val corrected=input.copyOf()
        val syn=syndromes(corrected,p.n,p.t,gf)
        if(syn.all{it==0})return DvbS2BchResult(true,corrected.copyOfRange(0,p.k/8),0,"BCH clean.")
        val locator=berlekampMassey(syn,gf)
        val degree=locator.lastIndex
        if(degree !in 1..p.t)return DvbS2BchResult(false,ByteArray(0),-1,"BCH locator degree exceeds t.")
        val roots=ArrayList<Int>()
        for(j in 0 until p.n) {
            val x=gf.exp[(gf.order-(j%gf.order))%gf.order]
            var value=0;var power=1
            for(coef in locator){value=value xor gf.mul(coef,power);power=gf.mul(power,x)}
            if(value==0)roots.add(j)
        }
        if(roots.size!=degree)return DvbS2BchResult(false,ByteArray(0),-1,"BCH root count mismatch.")
        for(j in roots) {
            val bit=p.n-1-j;val byte=bit ushr 3;val shift=7-(bit and 7)
            corrected[byte]=(corrected[byte].toInt() xor (1 shl shift)).toByte()
        }
        if(syndromes(corrected,p.n,p.t,gf).any{it!=0})
            return DvbS2BchResult(false,ByteArray(0),-1,"BCH syndrome verification failed.")
        return DvbS2BchResult(true,corrected.copyOfRange(0,p.k/8),roots.size,"BCH corrected ${roots.size} error(s).")
    }

    private fun syndromes(data:ByteArray,n:Int,t:Int,gf:Gf):IntArray {
        val s=IntArray(2*t)
        for(bit in 0 until n) {
            if(((data[bit ushr 3].toInt() ushr (7-(bit and 7))) and 1)==0)continue
            val power=n-1-bit
            for(i in 1..2*t)s[i-1]=s[i-1] xor gf.exp[(i*power)%gf.order]
        }
        return s
    }

    private fun berlekampMassey(s:IntArray,gf:Gf):IntArray {
        val c=IntArray(s.size+1);val b=IntArray(s.size+1)
        c[0]=1;b[0]=1
        var l=0;var shift=1;var previous=1
        for(n in s.indices) {
            var d=s[n]
            for(i in 1..l)d=d xor gf.mul(c[i],s[n-i])
            if(d==0){shift++;continue}
            val old=c.copyOf();val scale=gf.div(d,previous)
            for(i in 0..(s.size-shift))if(b[i]!=0)c[i+shift]=c[i+shift] xor gf.mul(scale,b[i])
            if(2*l<=n){l=n+1-l;for(i in b.indices)b[i]=old[i];previous=d;shift=1}else shift++
        }
        return c.copyOf(l+1)
    }

    private class Gf(val bits:Int,primitive:Int) {
        val order=(1 shl bits)-1
        val exp=IntArray(order*2)
        private val log=IntArray(order+1){-1}
        init {
            var v=1
            for(i in 0 until order) {
                exp[i]=v;log[v]=i;v=v shl 1
                if((v and (1 shl bits))!=0)v=v xor primitive
                v=v and order
            }
            for(i in order until exp.size)exp[i]=exp[i-order]
        }
        fun mul(a:Int,b:Int):Int=if(a==0||b==0)0 else exp[log[a]+log[b]]
        fun div(a:Int,b:Int):Int {
            require(b!=0);if(a==0)return 0
            var i=log[a]-log[b];if(i<0)i+=order
            return exp[i]
        }
    }
}

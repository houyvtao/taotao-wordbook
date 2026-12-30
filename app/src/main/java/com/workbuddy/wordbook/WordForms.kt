package com.workbuddy.wordbook

/**
 * 词形变化：内置不规则动词表 + 规则变形。
 * 根据词典返回的词性（名词/动词/形容词）生成对应变形。
 */
object WordForms {

    /** 不规则动词表：原形 to (过去式, 过去分词) */
    private val IRREGULAR = mapOf(
        "be" to ("was/were" to "been"), "have" to ("had" to "had"),
        "do" to ("did" to "done"), "go" to ("went" to "gone"),
        "say" to ("said" to "said"), "get" to ("got" to "gotten"),
        "make" to ("made" to "made"), "know" to ("knew" to "known"),
        "take" to ("took" to "taken"), "see" to ("saw" to "seen"),
        "come" to ("came" to "come"), "think" to ("thought" to "thought"),
        "give" to ("gave" to "given"), "find" to ("found" to "found"),
        "tell" to ("told" to "told"), "feel" to ("felt" to "felt"),
        "leave" to ("left" to "left"), "put" to ("put" to "put"),
        "bring" to ("brought" to "brought"), "begin" to ("began" to "begun"),
        "keep" to ("kept" to "kept"), "hold" to ("held" to "held"),
        "write" to ("wrote" to "written"), "stand" to ("stood" to "stood"),
        "hear" to ("heard" to "heard"), "let" to ("let" to "let"),
        "mean" to ("meant" to "meant"), "meet" to ("met" to "met"),
        "run" to ("ran" to "run"), "pay" to ("paid" to "paid"),
        "sit" to ("sat" to "sat"), "speak" to ("spoke" to "spoken"),
        "lie" to ("lay" to "lain"), "lead" to ("led" to "led"),
        "read" to ("read" to "read"), "grow" to ("grew" to "grown"),
        "lose" to ("lost" to "lost"), "fall" to ("fell" to "fallen"),
        "send" to ("sent" to "sent"), "build" to ("built" to "built"),
        "understand" to ("understood" to "understood"), "draw" to ("drew" to "drawn"),
        "break" to ("broke" to "broken"), "spend" to ("spent" to "spent"),
        "cut" to ("cut" to "cut"), "rise" to ("rose" to "risen"),
        "drive" to ("drove" to "driven"), "buy" to ("bought" to "bought"),
        "wear" to ("wore" to "worn"), "choose" to ("chose" to "chosen"),
        "eat" to ("ate" to "eaten"), "sleep" to ("slept" to "slept"),
        "fight" to ("fought" to "fought"), "drink" to ("drank" to "drunk"),
        "win" to ("won" to "won"), "teach" to ("taught" to "taught"),
        "catch" to ("caught" to "caught"), "sell" to ("sold" to "sold"),
        "beat" to ("beat" to "beaten"), "sing" to ("sang" to "sung"),
        "hit" to ("hit" to "hit"), "swim" to ("swam" to "swum"),
        "ring" to ("rang" to "rung"), "shake" to ("shook" to "shaken"),
        "blow" to ("blew" to "blown"), "fly" to ("flew" to "flown"),
        "ride" to ("rode" to "ridden"), "show" to ("showed" to "shown"),
        "throw" to ("threw" to "thrown"), "stick" to ("stuck" to "stuck"),
        "strike" to ("struck" to "struck"), "forget" to ("forgot" to "forgotten"),
        "hide" to ("hid" to "hidden"), "steal" to ("stole" to "stolen"),
        "tear" to ("tore" to "torn"), "wake" to ("woke" to "woken"),
        "wear" to ("wore" to "worn"), "weave" to ("wove" to "woven"),
        "seek" to ("sought" to "sought"), "bring" to ("brought" to "brought"),
        "buy" to ("bought" to "bought"), "think" to ("thought" to "thought"),
        "hurt" to ("hurt" to "hurt"), "shut" to ("shut" to "shut"),
        "spread" to ("spread" to "spread"), "mistake" to ("mistook" to "mistaken")
    )

    data class Form(val label: String, val word: String)

    fun forWord(word: String, posTags: Set<String>): List<Form> {
        val w = word.trim().lowercase()
        if (w.isEmpty() || w.contains(" ") || w.length > 24) return emptyList()
        val forms = mutableListOf<Form>()
        val isVerb = posTags.any { it.startsWith("verb") }
        val isNoun = posTags.any { it.startsWith("noun") }
        val isAdj = posTags.any { it.startsWith("adjective") }
        val hasPos = isVerb || isNoun || isAdj

        if (isVerb) {
            val irregular = IRREGULAR[w]
            if (irregular != null) {
                forms.add(Form("过去式", irregular.first))
                forms.add(Form("过去分词", irregular.second))
            } else {
                forms.add(Form("过去式", regularPast(w)))
                forms.add(Form("过去分词", regularPast(w)))
            }
            forms.add(Form("现在分词", regularIng(w)))
            forms.add(Form("三单", regularThird(w)))
        }
        if (isNoun) {
            forms.add(Form("复数", regularPlural(w)))
        }
        if (isAdj) {
            forms.add(Form("比较级", comparative(w)))
            forms.add(Form("最高级", superlative(w)))
        }
        // 没识别出词性时不动猜测，避免误导
        if (!hasPos) return emptyList()
        return forms.filter { it.word.isNotBlank() }
    }

    private fun isCvc(w: String): Boolean {
        if (w.length < 3) return false
        val vowels = "aeiou"
        val a = w[w.length - 3].lowercaseChar()
        val b = w[w.length - 2].lowercaseChar()
        val c = w[w.length - 1].lowercaseChar()
        if (c in "wxy") return false
        return !vowels.contains(a) && vowels.contains(b) && !vowels.contains(c)
    }

    private fun regularPast(w: String): String = when {
        w.endsWith("e") -> w + "d"
        w.endsWith("y") && w.length > 1 && !"aeiou".contains(w[w.length - 2]) ->
            w.dropLast(1) + "ied"
        isCvc(w) -> w + w.last() + "ed"
        else -> w + "ed"
    }

    private fun regularIng(w: String): String = when {
        w.endsWith("ie") -> w.dropLast(2) + "ying"
        w.endsWith("e") && !w.endsWith("ee") && w != "be" -> w.dropLast(1) + "ing"
        isCvc(w) -> w + w.last() + "ing"
        else -> w + "ing"
    }

    private fun regularThird(w: String): String = when {
        w.endsWith("s") || w.endsWith("x") || w.endsWith("z") ||
                w.endsWith("ch") || w.endsWith("sh") -> w + "es"
        w.endsWith("y") && w.length > 1 && !"aeiou".contains(w[w.length - 2]) ->
            w.dropLast(1) + "ies"
        else -> w + "s"
    }

    private fun regularPlural(w: String): String = when {
        w.endsWith("s") || w.endsWith("x") || w.endsWith("z") ||
                w.endsWith("ch") || w.endsWith("sh") -> w + "es"
        w.endsWith("y") && w.length > 1 && !"aeiou".contains(w[w.length - 2]) ->
            w.dropLast(1) + "ies"
        else -> w + "s"
    }

    private fun comparative(w: String): String = when {
        w.endsWith("y") && w.length > 1 && !"aeiou".contains(w[w.length - 2]) ->
            w.dropLast(1) + "ier"
        w.endsWith("e") -> w + "r"
        isCvc(w) && w.length <= 6 -> w + w.last() + "er"
        else -> "more $w"
    }

    private fun superlative(w: String): String = when {
        w.endsWith("y") && w.length > 1 && !"aeiou".contains(w[w.length - 2]) ->
            w.dropLast(1) + "iest"
        w.endsWith("e") -> w + "st"
        isCvc(w) && w.length <= 6 -> w + w.last() + "est"
        else -> "most $w"
    }
}

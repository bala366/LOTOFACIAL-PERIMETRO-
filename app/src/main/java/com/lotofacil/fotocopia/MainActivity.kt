package com.lotofacil.fotocopia

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.DecimalFormat
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("lotofacil_fotocopia_state", MODE_PRIVATE) }
    private val db by lazy { AppDb(this) }

    private var draws: List<Set<Int>> = emptyList()
    private var selectedTxtUri: Uri? = null
    private var generatedGame: List<Int> = emptyList()
    private var generatedSignature: List<Int> = emptyList()
    private var backtest: Map<Int, Int> = emptyMap()
    private var lastModel: Model? = null

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var repeatInput: EditText
    private lateinit var gameText: TextView
    private lateinit var auditText: TextView
    private lateinit var btnAnalyze: Button
    private lateinit var btnGenerate: Button
    private lateinit var btnPdf: Button
    private lateinit var btnWheel: Button

    private val primes = setOf(2, 3, 5, 7, 11, 13, 17, 19, 23)
    private val fibonacci = setOf(1, 2, 3, 5, 8, 13, 21)

    data class Pattern(val scores: List<Int>, val count: Int)
    data class Model(
        val meanDistance11: Double,
        val medianDistance11: Int,
        val window: Int,
        val patterns: List<Pattern>,
        val sampleCount: Int,
        val sumMean: Double,
        val sumSd: Double,
        val primeMean: Double,
        val fibMean: Double,
        val oddMean: Double
    )
    data class Candidate(val nums: IntArray, val signature: IntArray, val score: Double)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        restoreState()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(250, 248, 252))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(22, 18, 22, 18)
            setBackgroundColor(Color.rgb(106, 27, 154))
        }
        header.addView(ImageView(this).apply { setImageResource(R.drawable.ic_lotofacil) }, LinearLayout.LayoutParams(66, 66))
        header.addView(TextView(this).apply {
            text = "  LOTOFÁCIL FOTOCÓPIA DE PADRÃO"
            textSize = 20f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(header)

        val scroll = ScrollView(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 18, 20, 42)
        }
        fun button(label: String, action: () -> Unit): Button = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            setOnClickListener { action() }
            body.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 9 })
        }

        status = TextView(this).apply { text = "Nenhum TXT carregado"; textSize = 16f; setPadding(4, 8, 4, 12) }
        body.addView(status)
        button("1. Carregar resultados TXT") { chooseTxt() }
        btnAnalyze = button("2. Estudar tudo e gravar no SQLite") { buildHistoricalModel() }

        body.addView(label("REPETIDAS DO ÚLTIMO RESULTADO"))
        repeatInput = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("repeat_target", 9).toString())
            hint = "Ex.: 9"
        }
        body.addView(repeatInput, LinearLayout.LayoutParams(-1, -2))
        btnGenerate = button("3. Montar jogo fotocópia de padrão") { generateGame() }

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = 0 }
        body.addView(progress, LinearLayout.LayoutParams(-1, 32))
        progressText = TextView(this).apply { text = "Progresso: 0%"; setPadding(4, 4, 4, 14) }
        body.addView(progressText)

        body.addView(label("JOGO ESTRATÉGICO — 15 DEZENAS"))
        gameText = TextView(this).apply { text = "Aguardando"; textSize = 22f; setPadding(6, 8, 6, 14) }
        body.addView(gameText)
        body.addView(label("AUDITORIA / PADRÃO / PERÍMETRO / BACKTEST"))
        auditText = TextView(this).apply { text = "Aguardando"; textSize = 14f; setPadding(6, 8, 6, 14) }
        body.addView(auditText)

        btnPdf = button("Gerar PDF de desempenho") { createPdf(false) }.apply { isEnabled = false }
        btnWheel = button("Gerar volante em PDF") { createPdf(true) }.apply { isEnabled = false }

        body.addView(TextView(this).apply {
            text = "Regra do motor: ele NÃO copia um resultado histórico de 15 pontos e NÃO aceita candidato excessivamente quente no perímetro recente. Estuda distância 11→15, assinatura dos concursos anteriores, soma, primos, Fibonacci, ímpares, repetidas e ciclo/atraso. O objetivo é buscar um padrão semelhante aos padrões históricos, sem prometer premiação."
            textSize = 13f
            setPadding(4, 16, 4, 4)
        })
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun label(s: String) = TextView(this).apply {
        text = s; textSize = 15f; setTypeface(typeface, Typeface.BOLD); setPadding(4, 14, 4, 4)
    }

    private fun chooseTxt() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
        }
        startActivityForResult(i, 1001)
    }

    @Deprecated("Compatibilidade sem bibliotecas extras")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            1001 -> {
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                selectedTxtUri = uri
                prefs.edit().putString("txt_uri", uri.toString()).apply()
                loadTxt(uri)
            }
            2001 -> writePdf(uri, false)
            2002 -> writePdf(uri, true)
        }
    }

    private fun loadTxt(uri: Uri) {
        status.text = "Carregando e auditando TXT..."
        executor.execute {
            try {
                val parsed = mutableListOf<Set<Int>>()
                contentResolver.openInputStream(uri)!!.use { input ->
                    BufferedReader(InputStreamReader(input)).useLines { lines ->
                        lines.forEach { line ->
                            val nums = parseLine(line)
                            if (nums.size == 15) parsed.add(nums.toSet())
                        }
                    }
                }
                if (parsed.size < 10) throw IllegalArgumentException("Foram encontrados apenas ${parsed.size} concursos válidos. Cada concurso precisa ter 15 dezenas de 01 a 25.")
                draws = parsed
                persistDrawsToDb(parsed)
                val fileName = displayName(uri)
                runOnUiThread {
                    status.text = "TXT confirmado: $fileName • ${draws.size} concursos"
                    auditText.text = "Arquivo validado. SQLite atualizado com ${draws.size} resultados. A última linha válida do TXT é tratada como o concurso mais recente."
                    btnAnalyze.isEnabled = true
                    btnGenerate.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Falha: ${e.message}" }
            }
        }
    }

    private fun parseLine(line: String): List<Int> {
        val nums = Regex("(?<!\\d)(?:0?[1-9]|1\\d|2[0-5])(?!\\d)").findAll(line)
            .mapNotNull { it.value.toIntOrNull() }.toList()
        if (nums.size == 15 && nums.toSet().size == 15) return nums
        if (nums.size >= 15) {
            for (start in (nums.size - 15) downTo 0) {
                val w = nums.drop(start).take(15)
                if (w.size == 15 && w.toSet().size == 15 && w.all { it in 1..25 }) return w
            }
        }
        return emptyList()
    }

    private fun persistDrawsToDb(list: List<Set<Int>>) {
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            w.delete("results", null, null)
            list.forEachIndexed { idx, set ->
                val cv = ContentValues().apply {
                    put("idx", idx)
                    put("numbers", set.sorted().joinToString(","))
                }
                w.insertOrThrow("results", null, cv)
            }
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
    }

    private fun buildHistoricalModel() {
        if (draws.isEmpty()) { toast("Carregue o TXT primeiro"); return }
        btnAnalyze.isEnabled = false
        btnGenerate.isEnabled = false
        progress.progress = 0
        executor.execute {
            val started = System.currentTimeMillis()
            val distances11 = mutableListOf<Int>()
            val sql = db.writableDatabase
            sql.beginTransaction()
            try {
                sql.delete("fingerprints", null, null)
                sql.delete("target_features", null, null)
                val n = draws.size

                // 1) Mede de trás para frente quantos concursos separam o 11 do 15.
                for (targetIdx in (n - 1) downTo 1) {
                    val target = draws[targetIdx]
                    var nearest11: Int? = null
                    val maxLook = minOf(40, targetIdx)
                    for (distance in 1..maxLook) {
                        val points = target.intersect(draws[targetIdx - distance]).size
                        if (points == 11 && nearest11 == null) nearest11 = distance
                        val cv = ContentValues().apply {
                            put("target_idx", targetIdx)
                            put("distance", distance)
                            put("points", points)
                        }
                        sql.insert("fingerprints", null, cv)
                    }
                    nearest11?.let { distances11.add(it) }
                    if (targetIdx % 30 == 0) {
                        val done = (n - targetIdx).coerceAtLeast(1)
                        updateProgress((done * 35 / max(1, n - 1)), "Medindo distância 11 → 15")
                    }
                }

                val mean = if (distances11.isNotEmpty()) distances11.average() else 5.0
                val median = if (distances11.isNotEmpty()) distances11.sorted()[distances11.size / 2] else 5
                val window = mean.roundToInt().coerceIn(3, 10)

                // 2) Aprende somente perímetros 'normais': sem 13, 14 ou 15 antes do alvo.
                val patternCounts = linkedMapOf<String, Int>()
                val sums = mutableListOf<Double>()
                val primeCounts = mutableListOf<Double>()
                val fibCounts = mutableListOf<Double>()
                val oddCounts = mutableListOf<Double>()

                for (targetIdx in (n - 1) downTo window) {
                    val target = draws[targetIdx]
                    val sig = (window downTo 1).map { d -> target.intersect(draws[targetIdx - d]).size }
                    val count11 = sig.count { it == 11 }
                    val normal = sig.none { it >= 13 } && sig.toSet().size >= 2 && count11 in 1..max(2, window / 2 + 1)
                    if (normal) {
                        val key = sig.joinToString("-")
                        patternCounts[key] = (patternCounts[key] ?: 0) + 1
                    }
                    val sum = target.sum().toDouble()
                    val pc = target.count { it in primes }.toDouble()
                    val fc = target.count { it in fibonacci }.toDouble()
                    val oc = target.count { it % 2 == 1 }.toDouble()
                    sums.add(sum); primeCounts.add(pc); fibCounts.add(fc); oddCounts.add(oc)
                    val cv = ContentValues().apply {
                        put("target_idx", targetIdx); put("sum_value", sum)
                        put("prime_count", pc); put("fib_count", fc); put("odd_count", oc)
                        put("signature", sig.joinToString(",")); put("normal_perimeter", if (normal) 1 else 0)
                    }
                    sql.insert("target_features", null, cv)
                    if (targetIdx % 30 == 0) {
                        val done = (n - targetIdx).coerceAtLeast(1)
                        updateProgress(35 + (done * 50 / max(1, n - window)), "Aprendendo padrão, soma, primo e Fibonacci")
                    }
                }

                val patterns = patternCounts.entries.sortedByDescending { it.value }.take(120).map {
                    Pattern(it.key.split("-").map(String::toInt), it.value)
                }
                val model = Model(
                    meanDistance11 = mean,
                    medianDistance11 = median,
                    window = window,
                    patterns = patterns,
                    sampleCount = distances11.size,
                    sumMean = averageOf(sums, 195.0),
                    sumSd = stdOf(sums).coerceAtLeast(1.0),
                    primeMean = averageOf(primeCounts, 5.4),
                    fibMean = averageOf(fibCounts, 4.2),
                    oddMean = averageOf(oddCounts, 7.8)
                )
                lastModel = model
                saveModelToDb(model)
                sql.setTransactionSuccessful()
                val elapsed = (System.currentTimeMillis() - started) / 1000.0
                updateProgress(100, "Estudo concluído")
                runOnUiThread {
                    auditText.text = modelAudit(model, elapsed)
                    btnAnalyze.isEnabled = true
                    btnGenerate.isEnabled = true
                }
            } finally { sql.endTransaction() }
        }
    }

    private fun averageOf(values: List<Double>, fallback: Double) = if (values.isEmpty()) fallback else values.average()
    private fun stdOf(values: List<Double>): Double {
        if (values.size < 2) return 1.0
        val m = values.average()
        return sqrt(values.sumOf { (it - m).pow(2) } / values.size)
    }

    private fun saveModelToDb(model: Model) {
        val w = db.writableDatabase
        w.delete("model_patterns", null, null)
        model.patterns.forEach { p ->
            val cv = ContentValues().apply {
                put("window_size", model.window)
                put("signature", p.scores.joinToString(","))
                put("frequency", p.count)
                put("mean_distance_11", model.meanDistance11)
                put("median_distance_11", model.medianDistance11)
                put("sum_mean", model.sumMean); put("sum_sd", model.sumSd)
                put("prime_mean", model.primeMean); put("fib_mean", model.fibMean); put("odd_mean", model.oddMean)
            }
            w.insert("model_patterns", null, cv)
        }
    }

    private fun loadModelFromDb(): Model? {
        val r = db.readableDatabase.rawQuery(
            "SELECT window_size, signature, frequency, mean_distance_11, median_distance_11, sum_mean, sum_sd, prime_mean, fib_mean, odd_mean FROM model_patterns ORDER BY frequency DESC LIMIT 120", null
        )
        r.use {
            if (!it.moveToFirst()) return null
            val patterns = mutableListOf<Pattern>()
            var window = 5; var mean = 5.0; var median = 5
            var sumMean = 195.0; var sumSd = 20.0; var primeMean = 5.4; var fibMean = 4.2; var oddMean = 7.8
            do {
                window = it.getInt(0); mean = it.getDouble(3); median = it.getInt(4)
                sumMean = it.getDouble(5); sumSd = it.getDouble(6); primeMean = it.getDouble(7); fibMean = it.getDouble(8); oddMean = it.getDouble(9)
                patterns.add(Pattern(it.getString(1).split(",").map(String::toInt), it.getInt(2)))
            } while (it.moveToNext())
            return Model(mean, median, window, patterns, patterns.sumOf { p -> p.count }, sumMean, sumSd, primeMean, fibMean, oddMean)
        }
    }

    private fun generateGame() {
        if (draws.isEmpty()) { toast("Carregue o TXT primeiro"); return }
        val repeats = repeatInput.text.toString().toIntOrNull()?.coerceIn(5, 12) ?: 9
        prefs.edit().putInt("repeat_target", repeats).apply()
        val model = lastModel ?: loadModelFromDb()
        if (model == null) { toast("Primeiro execute o estudo histórico"); return }
        lastModel = model

        btnGenerate.isEnabled = false; btnAnalyze.isEnabled = false; btnPdf.isEnabled = false; btnWheel.isEnabled = false
        executor.execute {
            val started = System.currentTimeMillis()
            val last = draws.last().sorted().toIntArray()
            val outside = (1..25).filter { it !in last }.toIntArray()
            val total = combinationCount(last.size, repeats) * combinationCount(outside.size, 15 - repeats)
            val historical = draws.toHashSet()
            val recent = draws.takeLast(model.window)
            val currentDelay = currentDelays()
            var checked = 0L; var approved = 0L; var rejectedHot = 0L; var rejectedHistorical = 0L
            var best: Candidate? = null

            combinationsForEach(last, repeats) { a ->
                combinationsForEach(outside, 15 - repeats) { b ->
                    val nums = (a + b).sortedArray()
                    val set = nums.toSet()
                    checked++

                    // Não pega um jogo que já tenha sido resultado de 15 pontos.
                    if (set in historical) {
                        rejectedHistorical++
                    } else {
                        val sig = recent.map { set.intersect(it).size }.toIntArray()

                        // Perímetro normal: nada de 13, 14 ou 15 nos concursos recentes.
                        // Também evita sequência artificialmente quente de 11,11,11,11...
                        val count11 = sig.count { it == 11 }
                        val tooHot = sig.any { it >= 13 } || count11 > max(2, model.window / 2 + 1) || sig.toSet().size < 2
                        if (tooHot) {
                            rejectedHot++
                        } else {
                            val feature = featureScore(nums, model)
                            if (feature > -35.0) {
                                val similarity = patternSimilarity(sig, model.patterns.take(60))
                                val cycle = cycleScore(nums, currentDelay)
                                val perimeter = perimeterScore(sig)
                                val score = similarity + feature + cycle + perimeter
                                approved++
                                if (best == null || score > best!!.score) best = Candidate(nums, sig, score)
                            }
                        }
                    }

                    if (checked % 5000L == 0L) {
                        val pct = (checked * 100L / max(1L, total)).toInt().coerceAtMost(99)
                        updateProgress(pct, "Computando ${formatLong(checked)} / ${formatLong(total)} • aprovados ${formatLong(approved)}")
                    }
                }
            }

            val winner = best ?: run {
                runOnUiThread {
                    btnGenerate.isEnabled = true; btnAnalyze.isEnabled = true
                    auditText.text = "Nenhum candidato passou pelos filtros. Tente outra quantidade de repetidas."
                }
                return@execute
            }
            generatedGame = winner.nums.toList()
            generatedSignature = winner.signature.toList()
            backtest = backtestGame(generatedGame.toSet())
            val elapsed = (System.currentTimeMillis() - started) / 1000.0
            saveGeneratedState(repeats, elapsed, checked, approved, rejectedHot, rejectedHistorical)
            updateProgress(100, "Busca concluída")
            runOnUiThread {
                gameText.text = formatGame(generatedGame)
                auditText.text = generationAudit(model, repeats, checked, approved, rejectedHot, rejectedHistorical, elapsed)
                btnGenerate.isEnabled = true; btnAnalyze.isEnabled = true; btnPdf.isEnabled = true; btnWheel.isEnabled = true
            }
        }
    }

    private fun patternSimilarity(sig: IntArray, patterns: List<Pattern>): Double {
        if (patterns.isEmpty()) return 0.0
        var best = Double.NEGATIVE_INFINITY
        patterns.forEach { p ->
            if (p.scores.size != sig.size) return@forEach
            var distance = 0.0
            for (i in sig.indices) distance += abs(sig[i] - p.scores[i]).toDouble().pow(1.5)
            val freqBonus = ln(1.0 + p.count) * 2.0
            val s = 100.0 - distance * 4.0 + freqBonus
            if (s > best) best = s
        }
        return best
    }

    private fun featureScore(nums: IntArray, model: Model): Double {
        val sum = nums.sum().toDouble()
        val pc = nums.count { it in primes }.toDouble()
        val fc = nums.count { it in fibonacci }.toDouble()
        val oc = nums.count { it % 2 == 1 }.toDouble()
        val sumZ = abs(sum - model.sumMean) / model.sumSd
        val score = 28.0 - sumZ * 8.0 - abs(pc - model.primeMean) * 3.0 - abs(fc - model.fibMean) * 3.0 - abs(oc - model.oddMean) * 2.0
        return score
    }

    private fun perimeterScore(sig: IntArray): Double {
        if (sig.isEmpty()) return 0.0
        val count11 = sig.count { it == 11 }
        val count10 = sig.count { it == 10 }
        val diversity = sig.toSet().size
        val mean = sig.average()
        return count11 * 2.5 + count10 * 1.5 + diversity * 1.2 - abs(mean - 10.5) * 2.0
    }

    private fun currentDelays(): IntArray {
        val delays = IntArray(26) { draws.size }
        for (n in 1..25) {
            var d = 0
            for (i in draws.indices.reversed()) {
                if (n in draws[i]) break
                d++
            }
            delays[n] = d
        }
        return delays
    }

    private fun cycleScore(nums: IntArray, delays: IntArray): Double {
        val ds = nums.map { delays[it].toDouble() }
        val avg = if (ds.isEmpty()) 0.0 else ds.average()
        val hot = ds.count { it == 0.0 }
        val delayed = ds.count { it >= 2.0 }
        // Mistura números presentes recentemente e atrasados; evita extremos.
        return 10.0 - abs(avg - 0.8) * 3.0 - abs(hot - 9) * 0.6 - abs(delayed - 4) * 0.5
    }

    private fun backtestGame(game: Set<Int>): Map<Int, Int> {
        val out = mutableMapOf<Int, Int>()
        draws.forEach { d ->
            val p = game.intersect(d).size
            out[p] = (out[p] ?: 0) + 1
        }
        return out.toSortedMap(compareByDescending { it })
    }

    private fun generationAudit(model: Model, repeats: Int, checked: Long, approved: Long, rejectedHot: Long, rejectedHistorical: Long, elapsed: Double): String {
        val sig = generatedSignature.joinToString(" → ")
        val bt = (15 downTo 7).joinToString("\n") { p -> "$p pontos: ${backtest[p] ?: 0} vez(es)" }
        val actualRepeats = if (draws.isNotEmpty()) generatedGame.toSet().intersect(draws.last()).size else 0
        val sum = generatedGame.sum()
        val pc = generatedGame.count { it in primes }
        val fc = generatedGame.count { it in fibonacci }
        val oc = generatedGame.count { it % 2 == 1 }
        return """
SQLite / blacktest: OK
Concursos estudados: ${draws.size}
Perímetro adotado: ${model.window} concursos
Média histórica da distância 11 → 15: ${DecimalFormat("0.00").format(model.meanDistance11)}
Repetidas solicitadas / confirmadas: $repeats / $actualRepeats
Assinatura recente: $sig
Soma: $sum  • Primos: $pc  • Fibonacci: $fc  • Ímpares: $oc
Candidatos computados: ${formatLong(checked)}
Aprovados pelo padrão: ${formatLong(approved)}
Rejeitados por perímetro quente: ${formatLong(rejectedHot)}
Rejeitados por já terem sido 15 histórico: ${formatLong(rejectedHistorical)}
Tempo: ${DecimalFormat("0.0").format(elapsed)} s

BACKTEST DO JOGO FIXO CONTRA TODO O HISTÓRICO
$bt

Filtro principal: no perímetro recente o jogo não pode ter 13, 14 ou 15 pontos. Também não pode ser cópia exata de nenhum resultado histórico de 15 dezenas.
        """.trimIndent()
    }

    private fun modelAudit(model: Model, elapsed: Double): String {
        val top = model.patterns.take(10).joinToString("\n") { "${it.scores.joinToString("-")} • ${it.count} vez(es)" }
        return """
ESTUDO HISTÓRICO CONCLUÍDO
Concursos: ${draws.size}
Casos com 11 localizado antes do 15: ${model.sampleCount}
Distância média 11 → 15: ${DecimalFormat("0.00").format(model.meanDistance11)} concursos
Distância mediana: ${model.medianDistance11}
Perímetro aprendido: ${model.window}
Soma média dos resultados: ${DecimalFormat("0.0").format(model.sumMean)}
Primos médios: ${DecimalFormat("0.00").format(model.primeMean)}
Fibonacci médios: ${DecimalFormat("0.00").format(model.fibMean)}
Ímpares médios: ${DecimalFormat("0.00").format(model.oddMean)}
Tempo: ${DecimalFormat("0.0").format(elapsed)} s

PADRÕES NORMAIS MAIS REPETIDOS ANTES DO 15
$top

SQLite gravou resultados, fingerprints 11→15, características de soma/primo/Fibonacci/ímpar e padrões de perímetro.
Varredura feita do concurso mais recente para o mais antigo.
        """.trimIndent()
    }

    private fun saveGeneratedState(repeats: Int, elapsed: Double, checked: Long, approved: Long, rejectedHot: Long, rejectedHistorical: Long) {
        prefs.edit()
            .putString("generated_game", generatedGame.joinToString(","))
            .putString("generated_sig", generatedSignature.joinToString(","))
            .putInt("repeat_target", repeats)
            .putString("last_audit", generationAudit(lastModel ?: loadModelFromDb()!!, repeats, checked, approved, rejectedHot, rejectedHistorical, elapsed))
            .apply()
    }

    private fun restoreState() {
        val uriText = prefs.getString("txt_uri", null)
        if (uriText != null) {
            selectedTxtUri = Uri.parse(uriText)
            loadTxt(selectedTxtUri!!)
        }
        val game = prefs.getString("generated_game", null)
        if (!game.isNullOrBlank()) {
            generatedGame = game.split(",").mapNotNull { it.toIntOrNull() }
            generatedSignature = prefs.getString("generated_sig", "")!!.split(",").mapNotNull { it.toIntOrNull() }
            gameText.text = formatGame(generatedGame)
            auditText.text = prefs.getString("last_audit", "Estado recuperado do blacktest")
            btnPdf.isEnabled = generatedGame.size == 15
            btnWheel.isEnabled = generatedGame.size == 15
        }
    }

    private fun createPdf(wheel: Boolean) {
        if (generatedGame.size != 15) { toast("Gere um jogo primeiro"); return }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_TITLE, if (wheel) "LOTOFACIL_VOLANTE.pdf" else "LOTOFACIL_DESEMPENHO.pdf")
        }
        startActivityForResult(intent, if (wheel) 2002 else 2001)
    }

    private fun writePdf(uri: Uri, wheel: Boolean) {
        try {
            val doc = PdfDocument()
            val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
            val page = doc.startPage(pageInfo)
            val c = page.canvas
            val title = Paint().apply { textSize = 20f; typeface = Typeface.DEFAULT_BOLD }
            val text = Paint().apply { textSize = 12f }
            c.drawText(if (wheel) "LOTOFÁCIL — VOLANTE FOTOCÓPIA" else "LOTOFÁCIL — DESEMPENHO E AUDITORIA", 36f, 48f, title)
            if (wheel) {
                val chosen = generatedGame.toSet()
                val cellW = 82f; val cellH = 52f; val startX = 52f; val startY = 100f
                val ball = Paint().apply { textSize = 15f; textAlign = Paint.Align.CENTER }
                for (n in 1..25) {
                    val row = (n - 1) / 5; val col = (n - 1) % 5
                    val x = startX + col * cellW; val y = startY + row * cellH
                    val rect = android.graphics.RectF(x, y, x + 55f, y + 38f)
                    val p = Paint().apply { style = Paint.Style.STROKE; strokeWidth = if (n in chosen) 4f else 1f }
                    c.drawOval(rect, p)
                    c.drawText(n.toString().padStart(2, '0'), x + 27.5f, y + 24f, ball)
                }
                c.drawText("Jogo: ${formatGame(generatedGame)}", 36f, 430f, text)
                c.drawText("Soma: ${generatedGame.sum()} • Primos: ${generatedGame.count { it in primes }} • Fibonacci: ${generatedGame.count { it in fibonacci }}", 36f, 455f, text)
                c.drawText("Assinatura do perímetro: ${generatedSignature.joinToString(" - ")}", 36f, 480f, text)
            } else {
                val audit = prefs.getString("last_audit", "Sem auditoria salva") ?: "Sem auditoria salva"
                var y = 88f
                audit.lines().forEach { line ->
                    c.drawText(line.take(92), 36f, y, text); y += 18f
                    if (y > 805f) return@forEach
                }
            }
            doc.finishPage(page)
            contentResolver.openOutputStream(uri)!!.use { doc.writeTo(it) }
            doc.close()
            toast("PDF criado com sucesso")
        } catch (e: Exception) { toast("Erro ao gerar PDF: ${e.message}") }
    }

    private fun combinationsForEach(source: IntArray, k: Int, action: (IntArray) -> Unit) {
        if (k < 0 || k > source.size) return
        val buf = IntArray(k)
        fun rec(start: Int, depth: Int) {
            if (depth == k) { action(buf.copyOf()); return }
            val need = k - depth
            for (i in start..source.size - need) {
                buf[depth] = source[i]
                rec(i + 1, depth + 1)
            }
        }
        rec(0, 0)
    }

    private fun combinationCount(n: Int, k: Int): Long {
        if (k < 0 || k > n) return 0
        val kk = minOf(k, n - k)
        var r = 1L
        for (i in 1..kk) r = r * (n - kk + i) / i
        return r
    }

    private fun updateProgress(pct: Int, msg: String) {
        runOnUiThread {
            progress.progress = pct.coerceIn(0, 100)
            progressText.text = "$msg • ${pct.coerceIn(0, 100)}%"
        }
    }

    private fun displayName(uri: Uri): String {
        var name = "resultados.txt"
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx)
        }
        return name
    }

    private fun formatGame(nums: List<Int>) = nums.sorted().joinToString("  ") { it.toString().padStart(2, '0') }
    private fun formatLong(v: Long) = String.format("%,d", v).replace(',', '.')
    private fun toast(s: String) = runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }
}

class AppDb(context: Context) : SQLiteOpenHelper(context, "lotofacil_fotocopia.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE results (idx INTEGER PRIMARY KEY, numbers TEXT NOT NULL)")
        db.execSQL("CREATE TABLE fingerprints (id INTEGER PRIMARY KEY AUTOINCREMENT, target_idx INTEGER, distance INTEGER, points INTEGER)")
        db.execSQL("CREATE INDEX idx_fp_target ON fingerprints(target_idx)")
        db.execSQL("CREATE INDEX idx_fp_points_distance ON fingerprints(points, distance)")
        db.execSQL("CREATE TABLE target_features (id INTEGER PRIMARY KEY AUTOINCREMENT, target_idx INTEGER, sum_value REAL, prime_count REAL, fib_count REAL, odd_count REAL, signature TEXT, normal_perimeter INTEGER)")
        db.execSQL("CREATE TABLE model_patterns (id INTEGER PRIMARY KEY AUTOINCREMENT, window_size INTEGER, signature TEXT, frequency INTEGER, mean_distance_11 REAL, median_distance_11 INTEGER, sum_mean REAL, sum_sd REAL, prime_mean REAL, fib_mean REAL, odd_mean REAL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS model_patterns")
        db.execSQL("DROP TABLE IF EXISTS target_features")
        db.execSQL("DROP TABLE IF EXISTS fingerprints")
        db.execSQL("DROP TABLE IF EXISTS results")
        onCreate(db)
    }
}

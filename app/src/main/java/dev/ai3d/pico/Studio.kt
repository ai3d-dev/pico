package dev.ai3d.pico

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal val Mint = Color(0xFF9DF2D8)
internal val Muted = Color(0xFFC0CAD8)
private val Panel = Color(0x59202A36)
private val Border = Color(0x368DA2BB)
private val TextOnAccent = Color(0xFF10291F)
private val ErrorText = Color(0xFFFFB5B1)

private enum class Destination(val label: String) {
    CREATE("Create"),
    JOBS("Jobs"),
    TOOLS("Tools"),
    ACCOUNT("Account")
}

@Composable
internal fun Studio(studio: StudioState, modifier: Modifier = Modifier) {
    val connection by studio.connection.collectAsState()
    var destination by remember { mutableStateOf(Destination.CREATE) }
    var selectedWorkflow by remember { mutableStateOf<Workflow?>(null) }
    var selectedJob by remember(connection.serial) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val sampleTask = remember { PanelTask(scope) }
    val navigator = LocalSpatialNavigator.current
    val showJob: (String) -> Unit = {
        selectedJob = it
        selectedWorkflow = null
        destination = Destination.JOBS
    }

    Row(
        modifier.fillMaxSize().background(Color(0xD9111823)).padding(24.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(
            Modifier.width(188.dp).fillMaxHeight().clip(RoundedCornerShape(24.dp))
                .background(Panel).border(1.dp, Border, RoundedCornerShape(24.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_ai3d), null, Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)))
                Spacer(Modifier.width(10.dp))
                Text("AI3D Studio", style = PicoTheme.typography.titleMedium, color = Color.White)
            }
            Spacer(Modifier.height(10.dp))
            Destination.entries.forEach { tab ->
                Button(
                    onClick = {
                        if (tab != destination) selectedWorkflow = null
                        destination = tab
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (tab == destination) Mint else Color(0xFF263341),
                        contentColor = if (tab == destination) TextOnAccent else Color.White,
                    ),
                ) { Text(tab.label) }
            }
            Spacer(Modifier.weight(1f))
            Action("Try 3D preview", enabled = !sampleTask.busy) {
                sampleTask.run {
                    navigator.openSpatialPreview(studio, PreviewTarget(studio.sample(), "Field Camera", null))
                }
            }
            Text("Look right for the 3D preview →", color = Muted, style = PicoTheme.typography.bodySmall)
            sampleTask.message?.let { InlineMessage(it, true) }
            Text(
                when {
                    connection.restoring -> "Checking storage…"
                    connection.notice != null -> "Check Account"
                    connection.verified -> "AI3D verified"
                    connection.connected -> "Key unverified"
                    else -> "AI3D disconnected"
                },
                color = if (connection.verified) Mint else if (connection.notice != null) ErrorText else Muted,
                style = PicoTheme.typography.bodySmall,
            )
        }

        Box(Modifier.weight(1f).fillMaxHeight()) {
            key(destination) {
                when (destination) {
                    Destination.CREATE, Destination.TOOLS -> {
                        val workflow = selectedWorkflow
                        if (workflow != null) {
                            key(connection.workspace) {
                                WorkflowScreen(
                                    studio, workflow, connection,
                                    back = { selectedWorkflow = null },
                                    connect = { studio.context.openConnection() },
                                    onJob = showJob,
                                )
                            }
                        } else {
                            CatalogScreen(
                                studio, destination == Destination.TOOLS,
                                onSelect = { selectedWorkflow = it },
                            )
                        }
                    }
                    Destination.JOBS -> if (connection.connected) {
                        key(connection.serial) {
                            JobsScreen(studio, selectedJob) { selectedJob = it }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            SectionTitle("Jobs", "Track generations and open their results.")
                            connection.notice?.let { InlineMessage(it, true) }
                            Action("Connect AI3D", primary = true) { studio.context.openConnection() }
                        }
                    }
                    Destination.ACCOUNT -> key(connection.serial) { AccountScreen(studio, connection) }
                }
            }
        }
    }
}

@Composable
private fun CatalogScreen(studio: StudioState, tools: Boolean, onSelect: (Workflow) -> Unit) {
    var workloads by remember { mutableStateOf<List<Workflow>?>(null) }
    var prices by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var failure by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    LaunchedEffect(attempt, tools) {
        failure = null
        try {
            workloads = if (tools) WorkflowCatalog.parse(studio.api.openApi()) else
                WorkflowCatalog.customerModels(studio.api.models())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.displayMessage()
        }
    }
    LaunchedEffect(attempt, tools) {
        if (tools) return@LaunchedEffect
        try {
            prices = studio.api.prices().objects().associate { it.value("model") to defaultEstimateLabel(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            prices = emptyMap()
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionTitle(
            if (tools) "AI3D tools" else "Create",
            if (tools) "Rig, inspect, compose, and manage your creations." else
                "Choose an AI3D model to turn a prompt or reference into an asset.",
        )
        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            textStyle = PicoTheme.typography.bodyLarge.copy(color = Color.White),
            placeholder = { Text(if (tools) "Search tools" else "Search models or providers", color = Muted) },
        )
        val cases = listOf("All", "3D", "Worlds", "Motion", "Media")
        if (!tools) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                cases.forEach { choice -> Action(choice, primary = choice == filter) { filter = choice } }
            }
        }
        failure?.let {
            InlineMessage(it, true)
            Action("Retry") { attempt++ }
        }
        val available = workloads
        if (available == null && failure == null) {
            CircularProgressIndicator()
        } else if (available != null) {
            val visible = available.filter { workflow ->
                val matches = "${workflow.title} ${workflow.id} ${workflow.provider} ${friendlyTask(workflow.task)}"
                    .contains(query.trim(), ignoreCase = true)
                matches && (tools || filter == "All" || group(workflow) == filter)
            }

            if (visible.isEmpty()) Text("No matching ${if (tools) "tools" else "models"}.", color = Muted)
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(visible, key = { it.id }) { workflow ->
                    SurfaceCard {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(workflow.title, color = Color.White, style = PicoTheme.typography.titleMedium)
                                val details = listOf(
                                    friendlyTask(workflow.task),
                                    workflow.provider,
                                    prices[workflow.id].orEmpty(),
                                    if (workflow.beta) "Beta" else "",
                                ).filter { it.isNotBlank() }.joinToString("  ·  ")
                                if (details.isNotBlank()) Text(details, color = Mint, style = PicoTheme.typography.bodySmall)
                                if (workflow.description.isNotBlank()) {
                                    Text(workflow.description, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Spacer(Modifier.width(16.dp))
                            Action("Set up", description = "Set up ${workflow.title}", onClick = { onSelect(workflow) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountScreen(studio: StudioState, connection: Connection) {
    val task = rememberPanelTask()
    var account by remember { mutableStateOf<org.json.JSONObject?>(null) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionTitle("Account", when {
            connection.restoring -> "Checking for a saved key…"
            connection.verified -> "AI3D verified your key."
            connection.connected -> "Check the connection to verify this key."
            else -> "Connect your own AI3D API key."
        })
        connection.notice?.let { InlineMessage(it, true) }
        if (connection.restoring) return@Column
        SurfaceCard {
            Text(
                when {
                    !connection.connected -> "Connect an AI3D key"
                    connection.remembered -> "Key remembered on this headset"
                    else -> "Key available for this session"
                },
                style = PicoTheme.typography.titleMedium,
                color = Color.White,
            )
            Text("Use an AI3D key with the models, permissions, and spending limits you need.", color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(if (connection.connected) "Replace key" else "Enter API key", primary = true) {
                    studio.context.openConnection()
                }
                Action("Open AI3D account") { studio.context.openWeb("https://api.ai3d.dev/v2/#account") }
                if (connection.connected || connection.remembered) {
                    Action(if (connection.connected) "Disconnect" else "Erase saved key") { confirmDisconnect = true }
                }
            }
        }
        if (confirmDisconnect) SurfaceCard {
            Text("Remove the key from this headset?", color = Color.White)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Action("Remove key") { studio.disconnect(connection.serial) }
                Action("Cancel") { confirmDisconnect = false }
            }
        }
        if (connection.connected) {
            Action("Check connection", enabled = !task.busy) {
                account = null
                task.run { account = studio.account() }
            }
            account?.let { result ->
                val balance = result.value("available_credit_nano_usd").toLongOrNull()
                val amount = balance?.let { BigDecimal.valueOf(it, 9).stripTrailingZeros().toPlainString() }
                InlineMessage(if (amount == null) "AI3D accepted your key." else "Available credits: $$amount USD")
            }
        }
        if (task.busy) CircularProgressIndicator()
        task.message?.let { InlineMessage(it, true) }
    }
}

@Composable
internal fun Action(
    label: String,
    enabled: Boolean = true,
    primary: Boolean = false,
    description: String? = null,
    onClick: () -> Unit,
) {
    val target = Modifier.heightIn(min = 52.dp)
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = if (description == null) target else target.semantics { contentDescription = description },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) Mint else Color(0xFF2B3948),
            contentColor = if (primary) TextOnAccent else Color.White,
        ),
    ) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun SectionTitle(title: String, summary: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = PicoTheme.typography.headlineLarge, color = Color.White)
        if (summary != null) Text(summary, color = Muted, style = PicoTheme.typography.bodyMedium)
    }
}

@Composable
internal fun SurfaceCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Panel)
            .border(1.dp, Border, RoundedCornerShape(20.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
internal fun InlineMessage(text: String, error: Boolean = false) {
    Text(
        text, color = if (error) ErrorText else Mint,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = PicoTheme.typography.bodyMedium,
    )
}

internal class PanelTask(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.displayMessage()
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberPanelTask(): PanelTask {
    val scope = rememberCoroutineScope()
    return remember(scope) { PanelTask(scope) }
}

internal fun Context.openConnection() {
    startActivity(Intent(this, SecureKeyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

internal fun Context.openWeb(uri: String) {
    val target = Uri.parse(uri)
    require(target.scheme == "https" && target.host == "api.ai3d.dev")
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun org.json.JSONObject.amount(nanos: String, usd: String): BigDecimal? =
    (value(nanos).toLongOrNull()?.let { BigDecimal.valueOf(it, 9) } ?: value(usd).toBigDecimalOrNull())
        ?.takeIf { it.signum() >= 0 && it.scale() in -9..18 && it.precision() <= 28 }

private fun BigDecimal.dollars(): String {
    val value = stripTrailingZeros()
    return "$" + value.setScale(maxOf(2, value.scale())).toPlainString()
}

internal fun defaultEstimateLabel(json: org.json.JSONObject): String {
    val estimate = json.amount("reserve_nano_usd", "reserve_estimate_usd")
    val rate = json.amount("unit_price_nano_usd", "unit_price_usd")
    val unit = json.value("unit")
    val seconds = json.value("seconds")
    return buildList {
        if (estimate != null) {
            val duration = if (seconds.isEmpty()) "" else " (${seconds}s)"
            add("Default estimate " + estimate.dollars() + duration)
        }
        if (rate != null && unit.isNotEmpty() && (estimate == null || rate.compareTo(estimate) != 0)) {
            add(rate.dollars() + "/" + unit)
        }
    }.joinToString(" · ")
}

internal fun priceLabel(json: org.json.JSONObject): String =
    json.amount("reserve_nano_usd", "reserve_estimate_usd")?.let {
        if (it.signum() == 0) "No credits reserved" else "Reserve up to " + it.dollars()
    }.orEmpty()

private fun friendlyTask(task: String) = task.replace('_', ' ').replaceFirstChar { it.uppercase() }

private fun group(workflow: Workflow): String = when {
    "motion" in workflow.task || listOf("rig", "retarget", "anigen").any { it in workflow.id } -> "Motion"
    "world" in workflow.task || "rgbd" in workflow.task || workflow.id in setOf("pi4", "apple-sharp") -> "Worlds"
    "3d" in workflow.task || "model" in workflow.task || "mesh" in workflow.task || "splat" in workflow.task -> "3D"
    else -> "Media"
}

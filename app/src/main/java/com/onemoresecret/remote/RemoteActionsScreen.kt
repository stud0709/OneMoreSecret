package com.onemoresecret.remote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.onemoresecret.PinField
import com.onemoresecret.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteActionsScreen(onBack: () -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text("Remote execution") }, navigationIcon = { TextButton(onClick = onBack) { Text("Back") } })
    }) { padding -> Box(Modifier.padding(padding)) { RemoteActionsContent() } }
}

/** Enrollment credentials stay in memory until placed in a protected binding. */
@Composable
fun RemoteActionsContent(pending: RemoteCredential? = null, onEnrolled: () -> Unit = {}) {
    val activity = LocalActivity.current as? FragmentActivity ?: return
    val repository = remember { RemoteActionRepository(activity) }
    var bindings by remember { mutableStateOf(repository.bindings()) }
    var editing by remember { mutableStateOf<RemoteBinding?>(null) }
    var creating by remember { mutableStateOf(pending != null) }
    var credentials by remember { mutableStateOf(pending?.let { listOf(it) } ?: emptyList()) }
    var name by remember { mutableStateOf(pending?.name ?: "") }
    var kind by remember { mutableStateOf(BindingKind.ACTION_PIN) }
    var fingerprint by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var repeatPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var delete by remember { mutableStateOf<RemoteBinding?>(null) }
    val results by RemoteTriggerDispatcher.results.collectAsState()
    val managementChanges by RemoteManagementClient.changes.collectAsState()
    LaunchedEffect(managementChanges) { bindings = repository.bindings() }
    fun manage(binding: RemoteBinding, change: String) {
        repository.open(activity, binding, { error = it }) { opened ->
            try {
                RemoteManagementClient.change(activity, opened, change)
                bindings = repository.bindings(); error = ""
            } catch (ex: Exception) { error = ex.message ?: "Could not queue change" }
        }
    }
    fun edit(binding: RemoteBinding) {
        repository.open(activity, binding, { error = it }) { existing ->
            editing = binding; creating = true; name = binding.name; kind = binding.kind
            fingerprint = binding.fingerprint; pin = ""; repeatPin = ""
            credentials = (existing + listOfNotNull(pending)).distinctBy { it.id }; error = ""
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.remote_execution_keypad_help))
        if (pending != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Terminal, contentDescription = "Script destination", modifier = Modifier.size(20.dp))
                    Text("${pending.receiver.take(8)}…", style = MaterialTheme.typography.titleMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Computer, contentDescription = "Computer", modifier = Modifier.size(20.dp))
                    Text(pending.machine, style = MaterialTheme.typography.titleMedium)
                }
            }
            Text("Create a binding below, or add this action to an existing binding.")
        } else {
            Text("Scan a companion's enrollment QR to add an action. One binding can trigger several computers.")
        }
        for (binding in bindings) {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(binding.name, style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(kindLabel(binding.kind), Modifier.weight(1f, fill = false))
                        if (binding.fingerprint) {
                            Icon(
                                Icons.Default.Fingerprint,
                                contentDescription = "Fingerprint required",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        EnabledIcon(binding.enabled, Modifier.size(20.dp))
                    }
                    val states = binding.actions.map { RemoteManagementClient.entry(activity, it.id) }
                    binding.actions.forEachIndexed { index, label ->
                        Text("${label.name} on ${label.machine}")
                        val state = states[index]
                        val expired = state?.pending?.let { System.currentTimeMillis()/1000 > it.createdAt + org.onemoresecret.protocol.RemoteManagement.RETENTION_SECONDS } == true
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (state != null && !state.deleted && !expired) {
                                EnabledIcon(state.enabled, Modifier.size(16.dp))
                            }
                            Text(
                                when {
                                    expired -> "Change expired — review and retry"
                                    state == null -> "Open Edit once to initialize state synchronization"
                                    state.deleted -> "revoked · ${state.status}"
                                    else -> state.displayStatus()
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    val waiting = states.any { state -> state?.pending?.let { System.currentTimeMillis()/1000 <= it.createdAt + org.onemoresecret.protocol.RemoteManagement.RETENTION_SECONDS } == true }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { edit(binding) }) { Text(if (pending == null) "Edit" else "Add action here") }
                        TextButton(enabled = !waiting, onClick = { manage(binding, if (binding.enabled) "disable" else "enable") }) {
                            Text(if (binding.enabled) "Disable" else "Enable")
                        }
                        TextButton(enabled = !waiting, onClick = { delete = binding }) { Text("Delete") }
                    }
                }
            }
        }
        if (creating) {
            HorizontalDivider()
            Text(if (editing == null) "New binding" else "Edit binding", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(name, { name = it }, label = { Text("Binding name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (editing == null) for (candidate in BindingKind.entries) {
                Row { RadioButton(selected = kind == candidate, onClick = { kind = candidate; if (candidate == BindingKind.PANIC) fingerprint = false }); Text(kindLabel(candidate), Modifier.padding(top = 12.dp)) }
            }
            if (kind == BindingKind.ACTION_PIN) {
                Text("This PIN triggers execution without changing the workspace lock state.")
                PinField(pin, { pin = it }, if (editing == null) "Action PIN" else "New PIN (blank to keep)", Modifier.fillMaxWidth())
                PinField(repeatPin, { repeatPin = it }, "Repeat PIN", Modifier.fillMaxWidth())
            }
            if (kind == BindingKind.PANIC) Text("Runs for every panic procedure. No additional fingerprint authentication.")
            else Row {
                Checkbox(fingerprint, { fingerprint = it })
                Text("Require PIN + fingerprint", Modifier.padding(top = 12.dp))
            }
            credentials.forEach { credential ->
                Row(Modifier.fillMaxWidth()) {
                    Text("${credential.name} on ${credential.machine}", Modifier.weight(1f).padding(top = 12.dp))
                    TextButton(onClick = { credentials = credentials.filterNot { it.id == credential.id } }) { Text("Remove") }
                }
            }
            Row {
                Button(onClick = {
                    try {
                        require(pin == repeatPin) { "PINs do not match" }
                        repository.save(name, kind, fingerprint, pin, credentials, editing)
                        bindings = repository.bindings(); editing = null; creating = false; credentials = emptyList(); pin = ""; repeatPin = ""; error = ""
                        if (pending != null) onEnrolled()
                    } catch (ex: Exception) { error = ex.message ?: "Could not save binding" }
                }) { Text("Save binding") }
                if (pending == null) TextButton(onClick = { creating = false; editing = null; credentials = emptyList(); pin = ""; repeatPin = "" }) { Text("Cancel") }
            }
        }
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        if (results.isNotEmpty()) {
            HorizontalDivider(); Text("Recent deliveries", style = MaterialTheme.typography.titleMedium)
            results.values.toList().asReversed().forEach { result ->
                key(result.execution) { RemoteResultCard(result) }
            }
        }
        Text("Enable, disable, and delete apply to all actions in the binding and all phones enrolled for those actions. A conflicting change requires review and retry.")
        Text("Delivery requires a running companion and an awake computer. Repeated PIN entries create new execution authorizations.")
    }
    delete?.let { b ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("Delete binding?") },
            text = { Text("Revoke every action in ${b.name} on its companion, including other enrolled phones? This cannot be undone. The binding is removed after confirmation; offline changes remain pending.") },
            confirmButton = { TextButton(onClick = {
                manage(b, "delete")
                if (editing?.id == b.id) { editing = null; creating = false; credentials = emptyList() }
                delete = null
            }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { delete = null }) { Text("Cancel") } })
    }
}

@Composable
private fun EnabledIcon(enabled: Boolean, modifier: Modifier) {
    Icon(
        imageVector = if (enabled) Icons.Default.CheckCircle else Icons.Default.PauseCircle,
        contentDescription = if (enabled) "Enabled" else "Disabled",
        modifier = modifier,
        tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun kindLabel(kind: BindingKind) = when (kind) {
    BindingKind.ACTION_PIN -> "Action PIN"
    BindingKind.NORMAL_UNLOCK -> "Normal unlock PIN"
    BindingKind.PANIC -> "Panic procedure"
}

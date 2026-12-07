package com.onemoresecret.remote

object RemotePinResolver {
    enum class Outcome { UNLOCK, ACTION, PANIC, INCORRECT }
    data class Resolution(val outcome: Outcome, val binding: RemoteBinding? = null)
    fun resolve(pin: String, normal: String?, panic: String?, bindings: List<RemoteBinding>): Resolution {
        if (pin.isEmpty()) return Resolution(Outcome.INCORRECT)
        if (!panic.isNullOrEmpty() && pin == panic) return Resolution(Outcome.PANIC)
        if (!normal.isNullOrEmpty() && pin == normal) return Resolution(Outcome.UNLOCK,
            bindings.firstOrNull { it.enabled && it.kind == BindingKind.NORMAL_UNLOCK })
        val action = bindings.firstOrNull { it.enabled && it.matches(pin) }
        return if (action == null) Resolution(Outcome.INCORRECT) else Resolution(Outcome.ACTION, action)
    }
}

package icu.gxb.subtrace.platform

import java.util.UUID

internal fun newId(): String = UUID.randomUUID().toString()

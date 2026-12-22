package icu.gxb.subtrace.platform

import com.github.f4b6a3.uuid.UuidCreator

internal fun newId(): String = UuidCreator.getTimeOrderedEpoch().toString()

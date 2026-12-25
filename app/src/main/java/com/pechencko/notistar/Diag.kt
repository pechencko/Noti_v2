package com.pechencko.notistar

/** Короткая диагностика, видна на главном экране приложения. */
object Diag {
    @Volatile var cap: String = "Право на снимок экрана: служба ещё не запускалась"
    @Volatile var shot: String = "Снимок для размытия: ещё не делался"
    @Volatile var pos: String = ""
}

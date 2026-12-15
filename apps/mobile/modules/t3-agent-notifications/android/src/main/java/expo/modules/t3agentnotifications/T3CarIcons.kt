package expo.modules.t3agentnotifications

import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat

internal object T3CarIcons {
  val COLOR_AMBER: CarColor = CarColor.createCustom(0xFFD97706.toInt(), 0xFFFBBF24.toInt())
  val COLOR_PURPLE: CarColor = CarColor.createCustom(0xFF7C3AED.toInt(), 0xFFC084FC.toInt())
  val COLOR_BLUE: CarColor = CarColor.createCustom(0xFF2563EB.toInt(), 0xFF60A5FA.toInt())
  val COLOR_RED: CarColor = CarColor.createCustom(0xFFDC2626.toInt(), 0xFFF87171.toInt())
  val COLOR_GREEN: CarColor = CarColor.createCustom(0xFF16A34A.toInt(), 0xFF4ADE80.toInt())
  val COLOR_SLATE: CarColor = CarColor.createCustom(0xFF64748B.toInt(), 0xFF94A3B8.toInt())

  fun forThread(carContext: CarContext, thread: CarThreadSummary): CarIcon = when {
    thread.phase == "waiting_for_approval" -> tinted(carContext, R.drawable.ic_car_approval, COLOR_AMBER)
    thread.phase == "waiting_for_input" -> tinted(carContext, R.drawable.ic_car_question, COLOR_PURPLE)
    thread.phase == "error" || thread.phase == "failed" -> tinted(carContext, R.drawable.ic_car_error, COLOR_RED)
    else -> tinted(carContext, R.drawable.ic_car_working, COLOR_BLUE)
  }

  fun tabAttention(carContext: CarContext): CarIcon =
    tinted(carContext, R.drawable.ic_car_tab_attention, CarColor.DEFAULT)

  fun tabWorking(carContext: CarContext): CarIcon =
    tinted(carContext, R.drawable.ic_car_working, CarColor.DEFAULT)

  fun tabAll(carContext: CarContext): CarIcon =
    tinted(carContext, R.drawable.ic_car_tab_all, CarColor.DEFAULT)

  fun reply(carContext: CarContext): CarIcon =
    tinted(carContext, R.drawable.ic_car_reply, CarColor.DEFAULT)

  fun expand(carContext: CarContext): CarIcon =
    tinted(carContext, R.drawable.ic_car_expand, CarColor.DEFAULT)

  fun optionTile(carContext: CarContext, recommended: Boolean): CarIcon =
    if (recommended) {
      tinted(carContext, R.drawable.ic_car_star, COLOR_AMBER)
    } else {
      tinted(carContext, R.drawable.ic_car_question, COLOR_BLUE)
    }

  fun optionRow(
    carContext: CarContext,
    multiSelect: Boolean,
    selected: Boolean,
    recommended: Boolean
  ): CarIcon = when {
    multiSelect && selected -> tinted(carContext, R.drawable.ic_car_checkbox_checked, COLOR_GREEN)
    multiSelect -> tinted(carContext, R.drawable.ic_car_checkbox_unchecked, COLOR_SLATE)
    recommended -> tinted(carContext, R.drawable.ic_car_star, COLOR_AMBER)
    else -> tinted(carContext, R.drawable.ic_car_radio_unchecked, COLOR_BLUE)
  }

  private fun tinted(
    carContext: CarContext,
    @DrawableRes resId: Int,
    color: CarColor
  ): CarIcon = CarIcon.Builder(IconCompat.createWithResource(carContext, resId))
    .setTint(color)
    .build()
}

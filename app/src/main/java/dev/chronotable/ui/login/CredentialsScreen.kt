package dev.chronotable.ui.login

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.TextAction
import dev.chronotable.ui.design.hairlineBottom

/**
 * 登录第一步：本应用自己画的表单（学号 / 密码）。
 * 填完之后进入内嵌网页，由网页完成加密与滑块验证。
 */
@Composable
fun CredentialsScreen(
    studentId: String,
    password: String,
    showPassword: Boolean,
    rememberCredentials: Boolean,
    message: String,
    canSubmit: Boolean,
    onStudentId: (String) -> Unit,
    onPassword: (String) -> Unit,
    onToggleShow: () -> Unit,
    onToggleRemember: () -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(AppColor.Bg)
            .imePadding()
            .windowInsetsPadding(WindowInsets.statusBars)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.xl),
    ) {
        Spacer(Modifier.height(Space.l))
        TextAction("取消", onClick = onBack)
        Spacer(Modifier.height(Space.xl))
        Text("登录教务系统", style = AppType.Large)
        Spacer(Modifier.height(Space.s))
        Text(
            "用学号和密码登录，应用只读取你自己的课表。\n验证码由你本人完成；记住后更新课表更省心。",
            style = AppType.Sub,
        )
        Spacer(Modifier.height(Space.xxl))

        FieldCard {
            FormRow(
                label = "学号",
                value = studentId,
                onValueChange = onStudentId,
                placeholder = "例如 2701240107",
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
            )
            Box(Modifier.fillMaxWidth().height(1.dp).background(AppColor.DividerSoft).padding(start = 96.dp))
            FormRow(
                label = "密码",
                value = password,
                onValueChange = onPassword,
                placeholder = "教务系统密码",
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                isPassword = true,
                masked = !showPassword,
                trailing = {
                    TextAction(if (showPassword) "隐藏" else "显示", onClick = onToggleShow, color = AppColor.Primary)
                },
            )
        }

        Spacer(Modifier.height(Space.m))
        RememberRow(checked = rememberCredentials, onToggle = onToggleRemember)

        if (message.isNotBlank()) {
            Spacer(Modifier.height(Space.m))
            Text(message, style = AppType.Sub.copy(color = AppColor.Danger))
        }

        Spacer(Modifier.height(Space.xxl))
        PrimaryButton("下一步", onClick = onSubmit, enabled = canSubmit)

        Spacer(Modifier.height(Space.l))
        Row(verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .padding(top = 5.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(AppColor.TextTertiary),
            )
            Spacer(Modifier.width(Space.s))
            Text(
                "下一步会在应用内打开学校登录页：学号密码已经替你填好，" +
                    "你只需要拖动滑块完成验证。应用的网络请求与浏览器完全一致，不会修改学校任何数据。",
                style = AppType.Caption,
            )
        }
        Spacer(Modifier.height(Space.xxxl))
    }
}

/**
 * 「记住账号密码」勾选行。
 *
 * 勾选后凭据以 AES-GCM + Keystore（独立密钥）加密落盘，仅保存在本机；
 * 会话有效期内刷新无需任何输入，会话失效时也能自动填好账号密码，只需完成滑块。
 */
@Composable
private fun RememberRow(checked: Boolean, onToggle: () -> Unit) {
    // Canvas 回调里不能调 @Composable，颜色先在 Composable 作用域取好
    val checkColor = AppColor.OnPrimary
    val boxColor = if (checked) AppColor.Primary else AppColor.Grouped
    val borderColor = if (checked) AppColor.Primary else AppColor.Divider
    Row(
        Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(Radius.s))
            .clickable { onToggle() }
            .padding(vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(boxColor)
                .border(
                    width = 1.dp,
                    color = borderColor,
                    shape = RoundedCornerShape(5.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                androidx.compose.foundation.Canvas(Modifier.size(13.dp)) {
                    drawPath(
                        path = androidx.compose.ui.graphics.Path().apply {
                            moveTo(size.width * 0.18f, size.height * 0.52f)
                            lineTo(size.width * 0.43f, size.height * 0.76f)
                            lineTo(size.width * 0.84f, size.height * 0.24f)
                        },
                        color = checkColor,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                            width = 2.dp.toPx(),
                            cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            join = androidx.compose.ui.graphics.StrokeJoin.Round,
                        ),
                    )
                }
            }
        }
        Spacer(Modifier.width(Space.s))
        Column {
            Text("记住账号密码", style = AppType.Body)
            Text(
                "加密保存在本机；更新课表时免于反复输入",
                style = AppType.Caption,
            )
        }
    }
}

@Composable
private fun FieldCard(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.l))
            .background(AppColor.Grouped),
    ) { content() }
}

@Composable
private fun FormRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboard: KeyboardOptions,
    isPassword: Boolean = false,
    masked: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(AppColor.Surface)
            .padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = AppType.Body, modifier = Modifier.width(72.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(placeholder, style = AppType.Body.copy(color = AppColor.TextTertiary), maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = AppType.Body.copy(color = AppColor.Text),
                cursorBrush = SolidColor(AppColor.Primary),
                keyboardOptions = keyboard,
                visualTransformation = if (isPassword && masked) PasswordVisualTransformation() else VisualTransformation.None,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(Space.s))
            trailing()
        }
    }
}
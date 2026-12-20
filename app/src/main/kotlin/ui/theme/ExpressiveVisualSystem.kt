package ui.theme

import androidx.compose.ui.graphics.Shape

internal enum class ExpressiveShapeRole {
    GroupLarge,
    ContentCard,
    NestedContainer,
    DenseContainer,
    Pill,
}


internal fun expressiveShape(role: ExpressiveShapeRole): Shape = when (role) {
    ExpressiveShapeRole.GroupLarge -> AsteriskShapeTokens.HeroContainer
    ExpressiveShapeRole.ContentCard -> AsteriskShapeTokens.PageCard
    ExpressiveShapeRole.NestedContainer -> AsteriskShapeTokens.InnerContainer
    ExpressiveShapeRole.DenseContainer -> AsteriskShapeTokens.SmallContainer
    ExpressiveShapeRole.Pill -> AsteriskShapeTokens.Pill
}

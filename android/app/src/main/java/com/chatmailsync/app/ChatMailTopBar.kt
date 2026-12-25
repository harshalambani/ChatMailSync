@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.chatmailsync.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The masthead bar: a postmark-blue banner rather than a flat
 * surface-colored bar, with the app's mark to the left of a serif wordmark.
 * [subtitle] is the small-caps eyebrow line under the title — reserved for
 * top-level tabs (Home/Chats/Settings); detail screens pass null and just get
 * mark+title.
 *
 * The mark is drawable/ic_masthead, NOT ic_launcher_foreground. It used to be
 * the latter, which is the adaptive-icon foreground layer and is groundless by
 * design because a launcher composites it over its own background. Painted
 * straight onto this navy band there was nothing beneath it: the chevron and
 * the envelope notch showed band colour through, and the mark had no container,
 * so it read as unfinished. ic_masthead is the ringed badge cut for this one
 * surface. Everywhere else — launcher, splash — the mark stands alone
 * with no ring, so do not reuse ic_masthead outside the banner.
 *
 * The band carries one row on most screens, and two when the Me row is
 * showing: a mark+wordmark(+pill) row always, and below it a second row for
 * whoever "Me" currently resolves to, wide enough to be its own >=48dp tap
 * target rather than a caption squeezed under the title. Screens without the
 * Me row (every pushed screen, Settings) must not pay for headroom they
 * never fill, so the band's height switches between [MastheadHeightOneRow]
 * and [MastheadHeightTwoRows] rather than being fixed at the taller value --
 * see `meVisible` below, which both the TopAppBar's expandedHeight and the
 * title box read so they never disagree.
 */
private val MastheadHeightOneRow = 88.dp

/** 112dp is the two-row band -- not a round number, what the mark+wordmark
 *  row, the Me row, and the padding between them actually need -- so a later
 *  row wanting headroom should get its own space rather than stretching
 *  this one again. */
private val MastheadHeightTwoRows = 112.dp

/**
 * The labelled back affordance: `← Chats`, not a bare arrow.
 *
 * A back arrow on its own says only "leave", and the feedback on this app was
 * exactly that it "is not very intuitive or obvious" -- it does not say what
 * you are leaving *to*, which on a screen reached from two places is the only
 * thing worth knowing.
 */
@Composable
private fun BackAffordance(label: String, onBack: () -> Unit) {
    TextButton(
        onClick = onBack,
        colors = ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        contentPadding = PaddingValues(start = 8.dp, end = 12.dp),
    ) {
        Icon(
            // AutoMirrored: this is now the app's only back arrow, so there is
            // no consistency reason left to keep the deprecated fixed-direction
            // one, and it flips correctly under a right-to-left locale.
            Icons.AutoMirrored.Filled.ArrowBack,
            // null, not "Back": the label beside it is already the button's
            // accessible name, and a description here makes a screen reader
            // announce the control twice.
            contentDescription = null,
            modifier = androidx.compose.ui.Modifier.size(18.dp),
        )
        Text(
            label,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            maxLines = 1,
            modifier = androidx.compose.ui.Modifier.padding(start = 4.dp),
        )
    }
}

/**
 * Where the connection pill goes when it is tapped, or null to leave it inert.
 *
 * A CompositionLocal rather than a ChatMailTopBar parameter because the pill is
 * on thirteen call sites and the destination is the same on all of them: making
 * each screen pass the same lambda is thirteen chances for one of them to be
 * the screen where the pill quietly stops working. MainActivity provides it
 * once around the NavHost.
 */
val LocalConnectionPillAction = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * UX-24: whether the masthead's own colour is a light one. The bar's colour decides, not the system's
 * theme setting: the app has a theme setting of its own.
 */
internal fun barIsLight(bar: Color): Boolean = bar.luminance() > 0.18f

/**
 * The connection pill: a coloured dot and two words, at the right-hand end of
 * the masthead.
 *
 * On the banner because that is where it was asked for -- "we need to make the
 * established connection more visual ... perhaps something on the banner
 * itself, with a green dot" -- and because the banner is the one surface on
 * every screen, so the answer to "is this thing actually working" is never
 * more than a glance away instead of living on the settings screen you would
 * only visit if you already suspected something was wrong.
 *
 * The words carry it, not the colour: a dot alone is a puzzle, and roughly one
 * man in twelve cannot tell this green from this red. The colour is the fast
 * path for everyone else, not the message.
 */
@Composable
private fun ConnectionPill(status: ConnectionStatus) {
    val open = LocalConnectionPillAction.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(CircleShape)
            // A faint wash of the band's own text colour, so the pill reads as
            // one object rather than a dot that happens to be near a word.
            .background(MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.14f))
            // It is a filled pill on a coloured band, which is the shape of a
            // button whatever it was drawn to be -- and it was not one, so the
            // taps it invited did nothing. Worse, once an account is set up
            // Home drops its "Not connected / Set up" row, leaving this as the
            // only thing on screen that mentions the connection at all. Now it
            // goes where it looks like it goes.
            .then(
                if (open != null) Modifier.clickable(onClickLabel = "Open mail account", onClick = open)
                else Modifier
            )
            .padding(horizontal = 8.dp, vertical = 4.dp)
            // One node to the screen reader, saying the whole thing in a
            // sentence -- "green, Connected" is not a sentence.
            .semantics { contentDescription = status.contentDescription },
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(status.dotColorOn(barIsLight(MaterialTheme.colorScheme.primary))),
        )
        Text(
            status.label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * The Me row: whoever the app currently thinks you are in an export, one tap
 * from the masthead of every top-level screen rather than buried in Settings.
 *
 * Its own >=48dp tap target, not a caption squeezed under the title -- this
 * is the same information Settings used to be the only place to find, so it
 * earns a real touch target rather than a label that merely happens to be
 * clickable. [label] and [source] come from [selfSenderDisplay], and
 * [description] from [selfSenderContentDescription] -- the two places that
 * derive them, so this row never re-derives the colour or spoken language on
 * its own.
 */
@Composable
private fun MeRow(label: String, source: SelfSenderSource, description: String, onClick: () -> Unit) {
    val color = source.headerColor(barIsLight(MaterialTheme.colorScheme.primary))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClickLabel = "Open Me", onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        Text(
            label,
            color = color,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // Weighted so a long "Me" label ellipsizes instead of pushing the
            // chevron off the end of the row at narrow widths (320dp).
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            // null: the row's own semantics block already says the whole
            // sentence, same reasoning as the back arrow above.
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun ChatMailTopBar(
    title: String,
    subtitle: String? = null,
    // Where back goes, in words. Set these instead of navigationIcon on any
    // screen that is pushed onto another -- the mark steps aside when they
    // are, because the top row cannot carry a badge, a labelled back and a
    // title without one of them being squeezed, and on a pushed screen the
    // badge is the least useful of the three.
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    // On by default: the point of putting the connection state on the banner
    // is that it is on every screen. Screens whose title is arbitrary
    // user-supplied text -- a chat name -- turn it off, because there the pill
    // would be competing with the one thing the title is for.
    showConnection: Boolean = true,
    // Off by default and opt-in per screen, deliberately -- unlike
    // showConnection this is not "on unless it would collide with
    // something": a screen that forgets to pass it should render exactly as
    // it did before this row existed, not gain a row nobody asked for. Only
    // Home and the chats list turn it on; it never shows alongside a labelled
    // back regardless of what the caller passes, for the same headroom
    // reason the mark steps aside.
    showMe: Boolean = false,
    meLabel: String = "",
    meSource: SelfSenderSource = SelfSenderSource.UNKNOWN,
    // The spoken counterpart of meLabel/meSource -- from
    // selfSenderContentDescription(), the same single source the caller
    // already uses for the label and colour, so this row and Settings' row
    // never drift into saying this two different ways.
    meDescription: String = "",
    onMeClick: (() -> Unit)? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val labelledBack = backLabel != null && onBack != null
    val meVisible = !labelledBack && showMe && onMeClick != null
    val mastheadHeight = if (meVisible) MastheadHeightTwoRows else MastheadHeightOneRow
    TopAppBar(
        expandedHeight = mastheadHeight,
        // Zero for the same reason the screen Scaffolds are zero: the
        // status-bar strip is already paid for by MainActivity's Scaffold,
        // and paying twice made an 88dp band render nearer 120dp.
        windowInsets = WindowInsets(0, 0, 0, 0),
        title = {
            // TopAppBar's own vertical placement of the title slot anchors
            // it toward the bottom of expandedHeight (matching Large/Medium
            // top-bar collapse behavior) rather than centering it, so with
            // an expandedHeight taller than the default this left a lot of
            // dead space above the content. A fixed-height box (not
            // fillMaxHeight — the slot's height constraint here is
            // unbounded, which blows fillMaxHeight up to fill the screen)
            // matching expandedHeight, centered inside, overrides that.
            //
            // The Me row lives in this same box, stacked under the
            // mark+wordmark row, rather than as a second TopAppBar slot --
            // TopAppBar only offers title/navigationIcon/actions, none of
            // which is "a second line the whole band tall enough to hold".
            Box(modifier = androidx.compose.ui.Modifier.height(mastheadHeight), contentAlignment = Alignment.CenterStart) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        // The pill is pushed to the far end of the slot rather than
                        // trailing the wordmark, so it sits in the same place on
                        // every screen regardless of how long the title is -- a
                        // status light that moves is one you have to look for.
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            // Weighted (and allowed to shrink below its own
                            // content size via fill = false) so a long title
                            // ellipsizes instead of overlapping or pushing off
                            // the connection pill/action icons at 320dp -- the
                            // mark+wordmark row previously had no width limit
                            // of its own here.
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            if (!labelledBack) Image(
                                painter = painterResource(R.drawable.ic_masthead),
                                contentDescription = null,
                                // 40dp, not the old 56dp. The Me row below now
                                // shares this band, and the badge gave up the
                                // headroom that row needs rather than the band
                                // growing by the row's full height -- the
                                // adaptive-foreground arithmetic this comment
                                // used to justify (72dp box, ~48dp of ink) no
                                // longer applies at this size, it is simply
                                // "as large as the new two-row band allows".
                                modifier = androidx.compose.ui.Modifier.size(40.dp),
                            )
                            Column(modifier = Modifier.weight(1f, fill = false)) {
                                Text(
                                    title,
                                    fontFamily = FontFamily.Serif,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 18.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                subtitle?.let {
                                    Text(
                                        it.uppercase(),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 1.4.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (showConnection) ConnectionPill(ConnectionState.current)
                    }
                    if (meVisible) MeRow(meLabel, meSource, meDescription, onMeClick!!)
                }
            }
        },
        navigationIcon = {
            if (backLabel != null && onBack != null) BackAffordance(backLabel, onBack) else navigationIcon()
        },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.primary,
            titleContentColor = MaterialTheme.colorScheme.onPrimary,
            navigationIconContentColor = MaterialTheme.colorScheme.onPrimary,
            actionIconContentColor = MaterialTheme.colorScheme.onPrimary,
        ),
    )
}

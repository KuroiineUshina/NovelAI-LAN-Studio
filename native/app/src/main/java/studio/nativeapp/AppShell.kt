package studio.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private val night=darkColorScheme(
    background=Color(0xFF0E0F12),surface=Color(0xFF16171B),surfaceContainerLowest=Color(0xFF25272D),
    surfaceContainerLow=Color(0xFF16171B),surfaceContainer=Color(0xFF16171B),surfaceContainerHigh=Color(0xFF1E2025),
    surfaceContainerHighest=Color(0xFF25272D),surfaceVariant=Color(0xFF25272D),onSurfaceVariant=Color(0xFFA4A8B3),
    onBackground=Color(0xFFECEEF2),onSurface=Color(0xFFECEEF2),primary=Color(0xFFB0A7FF),onPrimary=Color(0xFF201855),
    primaryContainer=Color(0xFF302A57),onPrimaryContainer=Color(0xFFE7E3FF),secondary=Color(0xFF4FD1A1),
    secondaryContainer=Color(0xFF40434D),onSecondaryContainer=Color(0xFFECEEF2),error=Color(0xFFFF8A9B),
    outline=Color(0xFF666976),outlineVariant=Color(0xFF303239))
private val daylight=lightColorScheme(
    background=Color(0xFFF3EEE4),surface=Color(0xFFFFFAF2),surfaceContainerLow=Color(0xFFFFFBF4),
    surfaceContainer=Color(0xFFFFFAF2),surfaceContainerHigh=Color(0xFFF3EDE4),surfaceContainerHighest=Color(0xFFE8E0D4),
    surfaceVariant=Color(0xFFE9E3DA),onSurfaceVariant=Color(0xFF4D5368),primary=Color(0xFF5141A2),
    primaryContainer=Color(0xFFE6E0FF),onPrimaryContainer=Color(0xFF24185F),
    secondary=Color(0xFF116A63),secondaryContainer=Color(0xFFDED8FC),onSecondaryContainer=Color(0xFF271D61),
    outline=Color(0xFF73768C),outlineVariant=Color(0xFFC9CDDD))

@Composable fun LanTheme(s:Studio){
    val dark=when(s.theme){"어둡게"->true;"밝게"->false;else->isSystemInDarkTheme()}
    val view=LocalView.current
    SideEffect{
        (view.context as? android.app.Activity)?.let{a->
            WindowCompat.getInsetsController(a.window,view).apply{
                isAppearanceLightStatusBars=!dark
                isAppearanceLightNavigationBars=!dark
            }
        }
    }
    MaterialTheme(colorScheme=if(dark)night else daylight,typography=studioTypography(s.font)){Home(s,dark)}
}

@Composable fun StudioIcon(index:Int){
    val ink=LocalContentColor.current
    Canvas(Modifier.size(24.dp)){
        scale(size.width/24f,pivot=Offset.Zero){
            val stroke=Stroke(1.8f,cap=StrokeCap.Round)
            fun line(a:Float,b:Float,c:Float,d:Float){drawLine(ink,Offset(a,b),Offset(c,d),1.8f,StrokeCap.Round)}
            when(index){
                0->{
                    val star=Path().apply{
                        moveTo(10f,3f);quadraticTo(11.5f,11f,18f,12.5f);quadraticTo(11.5f,14f,10f,22f)
                        quadraticTo(8.5f,14f,2f,12.5f);quadraticTo(8.5f,11f,10f,3f);close()
                    }
                    drawPath(star,ink,style=stroke)
                    line(18.5f,2f,18.5f,7f);line(16f,4.5f,21f,4.5f)
                }
                1->{
                    drawRoundRect(ink,Offset(3f,4f),Size(12f,16f),CornerRadius(2f),style=stroke)
                    line(7f,4f,7f,20f);line(18f,5f,21f,19f)
                }
                2->{
                    drawRoundRect(ink,Offset(2.5f,3f),Size(19f,18f),CornerRadius(3f),style=stroke)
                    drawCircle(ink,1.75f,Offset(8f,8.5f))
                    line(3f,17f,8f,13f);line(8f,13f,11f,16f);line(11f,16f,16.5f,10.5f);line(16.5f,10.5f,21f,15f)
                }
                3->{
                    drawArc(ink,202f,145f,false,Offset(3.5f,3.5f),Size(17f,17f),style=stroke)
                    drawArc(ink,22f,145f,false,Offset(3.5f,3.5f),Size(17f,17f),style=stroke)
                    line(20.5f,4.5f,20.5f,10f);line(15.5f,10f,20.5f,10f)
                    line(3.5f,19.5f,3.5f,14f);line(3.5f,14f,8.5f,14f)
                }
                4->for(x in listOf(3f,13.5f))for(y in listOf(3f,13.5f))
                    drawRoundRect(ink,Offset(x,y),Size(7.5f,7.5f),CornerRadius(2f),style=stroke)
                5->{
                    drawCircle(ink,4.2f,Offset(12f,12f),style=stroke)
                    for(i in 0..7)rotate(45f*i,Offset(12f,12f)){line(12f,2f,12f,4.5f)}
                }
                else->{
                    val moon=Path().apply{moveTo(12f,2.5f);cubicTo(-1f,3.8f,1f,22f,13.5f,21f)
                        quadraticTo(20f,20f,21.5f,13f);cubicTo(15f,16f,8f,10f,12f,2.5f);close()}
                    drawPath(moon,ink,style=stroke)
                }
            }
        }
    }
}

@Composable private fun Brand(s:Studio){
    Row(Modifier.clickable{ s.tab=0 }.heightIn(min=40.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(9.dp)){
        Image(androidx.compose.ui.res.painterResource(R.drawable.studio),null,
            Modifier.size(25.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)))
        Text("LAN Studio",fontSize=14.sp,fontWeight=FontWeight.Bold,maxLines=1)
    }
}

@Composable private fun PrimaryTabs(s:Studio,modifier:Modifier=Modifier){
    val selected=when(s.tab){0->0;2->1;1->2;4->when(s.tool){"정보"->3;"통계"->4;else->5};else->-1}
    val colors=MaterialTheme.colorScheme
    Row(modifier,horizontalArrangement=Arrangement.spacedBy(3.dp),verticalAlignment=Alignment.CenterVertically){
        listOf("생성","갤러리","인물","EXIF","통계","설정").forEachIndexed{i,label->
            val on=i==selected
            Surface(onClick={
                when(i){
                    0->s.tab=0
                    1->s.tab=2
                    2->{s.presetKind="person";s.tab=1}
                    3->{s.tool="정보";s.tab=4}
                    4->{s.tool="통계";s.tab=4}
                    else->s.showToken()
                }
            },modifier=Modifier.weight(if(i==1)1.22f else 1f)
                .testTag("nav-"+i).semantics{this.selected=on;role=Role.Tab},
                shape=RoundedCornerShape(8.dp),color=if(on)colors.surfaceContainerHighest else Color.Transparent){
                Box(Modifier.heightIn(min=38.dp).padding(vertical=6.dp),contentAlignment=Alignment.Center){
                    Text(label,fontSize=13.sp,lineHeight=18.sp,fontWeight=FontWeight.Bold,maxLines=1,
                        color=if(on)colors.onSurface else colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable private fun StatusActions(s:Studio,dark:Boolean,compact:Boolean,pending:Int,conflicts:Int){
    val c=MaterialTheme.colorScheme
    if(!s.nai.status.usable){
        val ink=if(dark)Color(0xFFF0B44C) else Color(0xFF805000)
        Box(Modifier.size(40.dp).semantics{contentDescription="NovelAI 토큰 설정"}.clickable{s.showToken()},contentAlignment=Alignment.Center){
            Canvas(Modifier.size(32.dp)){
                drawCircle(ink.copy(alpha=.12f))
                val u=size.width/32
                drawCircle(ink,3.8f*u,Offset(19.2f*u,12.8f*u),style=Stroke(1.6f*u))
                drawLine(ink,Offset(16.5f*u,15.5f*u),Offset(10f*u,22f*u),1.8f*u,StrokeCap.Round)
                drawLine(ink,Offset(12.5f*u,19.5f*u),Offset(14f*u,21f*u),1.6f*u)
            }
        }
    }
    val label=when{
        conflicts>0->"충돌 "+conflicts
        s.syncing->"동기화 중"
        s.link.pending->"승인 대기"
        s.link.linked && pending>0->"대기 "+pending.coerceAtMost(99)
        s.tab==3 && s.link.linked && !s.link.auto->"수동 동기화"
        s.link.linked && s.connection=="PC 연결됨"->"연결됨"
        s.link.linked->"연결"
        else->"연결"
    }
    val ink=if(conflicts>0)c.error else if(s.link.linked)c.secondary else if(s.tab==3)c.primary else c.onSurfaceVariant
    Row(Modifier.heightIn(min=40.dp).clickable{s.tab=3}.semantics{contentDescription="동기화"}
        .padding(horizontal=if(compact)4.dp else 9.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(4.dp)){
        Canvas(Modifier.size(16.dp)){
            val u=size.width/16
            val shield=Path().apply{
                moveTo(8*u,1*u);lineTo(14*u,3.6f*u);lineTo(14*u,7*u)
                quadraticTo(14*u,12*u,8*u,15*u);quadraticTo(2*u,12*u,2*u,7*u)
                lineTo(2*u,3.6f*u);close()
            }
            drawPath(shield,ink,style=Stroke(1.4f*u))
            drawLine(ink,Offset(5*u,8*u),Offset(7*u,10*u),1.3f*u)
            drawLine(ink,Offset(7*u,10*u),Offset(11*u,6*u),1.3f*u)
        }
        if(!compact)Text(label,color=ink,fontSize=13.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
        Chevron(ink=ink)
    }
    IconButton({s.changeTheme(if(dark)"밝게" else "어둡게")},modifier=Modifier.size(40.dp).semantics{contentDescription=if(dark)"밝게 전환" else "어둡게 전환"}){
        CompositionLocalProvider(LocalContentColor provides c.onSurfaceVariant){StudioIcon(if(dark)5 else 6)}
    }
}

@Composable fun Home(s:Studio,dark:Boolean){
    val tab=s.tab
    val editing=tab==1 && s.editingPreset!=null
    val pending=remember(s.all){s.all.count{it.pending}}+if(s.db.drafts.pending && s.draftConflict==null && s.db.prefs.getBoolean("syncDraft",true))1 else 0
    val conflicts=remember(s.all){s.all.count{it.conflict.isNotBlank()}}+if(s.draftConflict==null)0 else 1
    val snack=remember{SnackbarHostState()}
    LaunchedEffect(s.message){
        val announcement=s.message
        if(announcement !in listOf("내 기기에서 사용 중","이 기기에 저장","처리 중…","")){
            snack.showSnackbar(announcement,actionLabel="닫기",duration=SnackbarDuration.Short)
            if(s.message==announcement)s.message=""
        }
    }
    BackHandler(tab!=0 && !editing){s.tab=0}
    Scaffold(snackbarHost={SnackbarHost(snack)}){pad->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad).imePadding()){
            val scale=androidx.compose.ui.platform.LocalDensity.current.fontScale
            val width=maxWidth.value/scale
            val wide=width>=705
            val height=maxHeight
            val short=height<490.dp
            val compact=width<320 || wide && width<780
            val edge=if(width<345)12.dp else 16.dp
            Column(Modifier.fillMaxSize()){
                if(!editing && height>=230.dp){
                    Row(Modifier.fillMaxWidth().padding(horizontal=edge).heightIn(min=if(short)42.dp else 52.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Brand(s)
                        if(wide){
                            Spacer(Modifier.width(15.dp))
                            PrimaryTabs(s,Modifier.weight(1f).widthIn(max=560.dp))
                            Spacer(Modifier.width(16.dp))
                        }else Spacer(Modifier.weight(1f))
                        StatusActions(s,dark,compact,pending,conflicts)
                    }
                    if(!wide && height>270.dp)PrimaryTabs(s,Modifier.fillMaxWidth().padding(horizontal=edge))
                    Spacer(Modifier.height(if(short)3.dp else 12.dp))
                }
                if(s.busy)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                if(tab==0)Generate(s) else Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal=edge).padding(bottom=6.dp),
                    contentAlignment=Alignment.TopCenter){
                    Column(Modifier.widthIn(max=when(tab){1->760.dp;3,4->700.dp;else->1600.dp}).fillMaxSize(),
                        verticalArrangement=Arrangement.spacedBy(if(short)5.dp else 12.dp)){
                        when(tab){
                            1->Presets(s)
                            2->Gallery(s)
                            3->Sync(s)
                            else->MoreScreen(s)
                        }
                    }
                }
            }
        }
    }
}

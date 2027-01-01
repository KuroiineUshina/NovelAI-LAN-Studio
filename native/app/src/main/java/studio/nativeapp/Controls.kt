package studio.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import android.text.format.Formatter

@Composable fun Chevron(expanded:Boolean=false,toRight:Boolean=false,ink:Color=MaterialTheme.colorScheme.onSurfaceVariant){
    Canvas(Modifier.size(18.dp).graphicsLayer{rotationZ=if(toRight)-90f else if(expanded)180f else 0f}){
        drawLine(ink,Offset(size.width*.23f,size.height*.38f),Offset(size.width*.5f,size.height*.65f),1.7.dp.toPx(),StrokeCap.Round)
        drawLine(ink,Offset(size.width*.5f,size.height*.65f),Offset(size.width*.77f,size.height*.38f),1.7.dp.toPx(),StrokeCap.Round)
    }
}

@Composable fun OptionMenu(label:String,options:Map<String,String>,selected:String,modifier:Modifier=Modifier,pick:(String)->Unit){
    var show by remember{mutableStateOf(false)}
    Box(modifier){
        Surface(onClick={show=true},shape=RoundedCornerShape(14.dp),color=MaterialTheme.colorScheme.surfaceContainer,
            modifier=Modifier.fillMaxWidth().semantics{role=Role.DropdownList}){
            Row(Modifier.padding(horizontal=13.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                    Text(label,color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=12.sp,lineHeight=16.sp)
                    Text(options[selected]?:selected,fontSize=15.sp,lineHeight=21.sp,fontWeight=FontWeight.SemiBold)
                }
                Chevron(show,ink=MaterialTheme.colorScheme.primary)
            }
        }
        DropdownMenu(expanded=show,onDismissRequest={show=false},modifier=Modifier.widthIn(min=180.dp).heightIn(max=420.dp)){
            for((k,v) in options)DropdownMenuItem(text={
                Text(v,color=if(k==selected)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            },trailingIcon={if(k==selected)Text("✓")},onClick={show=false;pick(k)})
        }
    }
}

@Composable fun Strip(values:List<String>,selected:String,pick:(String)->Unit){
    val active=MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(13.dp),color=active.surfaceContainerLowest){
        Row(Modifier.padding(3.dp)){
            for(label in values){
                val on=label==selected
                Surface(onClick={pick(label)},modifier=Modifier.weight(1f).semantics{this.selected=on;role=Role.Tab},
                    color=if(on)active.secondaryContainer else Color.Transparent,shape=RoundedCornerShape(10.dp)){
                    Box(Modifier.heightIn(min=42.dp).padding(horizontal=3.dp,vertical=4.dp),contentAlignment=Alignment.Center){
                        Text(label,fontSize=13.sp,lineHeight=18.sp,fontWeight=if(on)FontWeight.SemiBold else FontWeight.Normal,
                            color=if(on)active.onSecondaryContainer else active.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable fun SyncBadge(s:Studio,detail:Boolean=false,pending:Int=0,conflicts:Int=0,narrow:Boolean=false){
    val colors=MaterialTheme.colorScheme
    val stored=s.link
    val label=when{
        s.syncing->"동기화 중"
        !detail && conflicts>0->"충돌 "+conflicts+"건"
        stored.pending->"승인 대기"
        !stored.linked->if(narrow)"미연결" else "PC 미연결"
        s.connection.isNotBlank()->s.connection
        stored.auto->"연결 확인 중"
        else->"수동 동기화"
    }
    val accent=when{
        !detail && conflicts>0->colors.error
        s.syncing->colors.primary
        s.connection=="PC 연결됨"->colors.secondary
        else->colors.onSurfaceVariant
    }
    val body:@Composable ()->Unit={
        Row(Modifier.padding(start=if(narrow)8.dp else 12.dp,end=if(detail)12.dp else 6.dp,top=7.dp,bottom=7.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if(narrow)4.dp else 6.dp)){
            Box(Modifier.size(7.dp).background(accent,CircleShape))
            Text(label,style=MaterialTheme.typography.labelMedium,color=accent,maxLines=1)
            if(!detail && pending>0 && conflicts==0)Text("대기 "+if(pending>99)"99+" else pending.toString(),fontSize=12.sp,color=colors.primary)
            if(!detail)Chevron(toRight=true,ink=accent)
        }
    }
    if(detail)Surface(shape=CircleShape,color=colors.surfaceContainerHighest,content=body)
    else Surface(onClick={s.tab=3},shape=CircleShape,color=colors.surfaceContainer,content=body)
}

@Composable fun SizeSummary(s:Studio,action:()->Unit){
    val p=s.draft.obj("parameters")
    Surface(onClick=action,color=MaterialTheme.colorScheme.primaryContainer.copy(alpha=.48f),
        shape=RoundedCornerShape(13.dp),modifier=Modifier.fillMaxWidth()){
        Row(Modifier.padding(horizontal=14.dp,vertical=11.dp),verticalAlignment=Alignment.CenterVertically){
            Text(p.text("width")+" × "+p.text("height")+"   /   "+p.text("steps")+" 스텝",fontSize=14.sp,
                fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
            Text("설정",fontSize=13.sp,color=MaterialTheme.colorScheme.primary)
            Chevron(toRight=true,ink=MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable fun actionColors():ButtonColors{
    val c=MaterialTheme.colorScheme
    return ButtonDefaults.buttonColors(containerColor=Color(0xFF5F4FD6),contentColor=Color.White,disabledContainerColor=c.surfaceContainerHighest,
        disabledContentColor=c.onSurfaceVariant.copy(alpha=.78f))
}

fun Library.freeSpace():String=Formatter.formatShortFileSize(ctx,root.usableSpace)

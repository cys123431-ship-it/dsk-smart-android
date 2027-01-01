package com.dskapp.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

enum class SettingsGroup(val label: String) {
    CONNECTION("서버·모델"),
    ANSWER("답변"),
    AUTOMATION("자동화·연결"),
    APP("화면·보안"),
    DATA("사용량·백업")
}

/** The parts of the settings page; [words] are what people may type to find one. */
enum class SettingsPart(val group: SettingsGroup, private val words: String) {
    SERVERS(SettingsGroup.CONNECTION, "AI 연결 서버 주소 API 키 모델 목록 연결 테스트 추가 삭제 Responses 로컬 ollama"),
    ROUTING(SettingsGroup.CONNECTION, "자동 선택 기능별 모델 이미지 음성 영상 대체 서버 장애 전환 비용 한도 상한 요금제 무료 정액제"),
    ANSWER(SettingsGroup.ANSWER, "답변 추론 단계 출력 토큰 길이 이어쓰기 매개변수 온도 temperature"),
    INSTRUCTIONS(SettingsGroup.ANSWER, "맞춤 지시문 시스템 프롬프트 말투 존댓말"),
    COMMANDS(SettingsGroup.ANSWER, "빠른 명령 프롬프트 저장 단추 번역 요약"),
    VOICE(SettingsGroup.ANSWER, "음성 읽어 주기 소리 목소리 자동 읽기"),
    LINKS(SettingsGroup.ANSWER, "링크 읽기 웹 검색 인터넷 검색 엔진"),
    SCHEDULE(SettingsGroup.AUTOMATION, "예약 작업 알림 매일 반복 자동"),
    PC(SettingsGroup.AUTOMATION, "PC 원격 컴퓨터 goose QR 테일스케일 tailscale 비밀 키"),
    PHONE(SettingsGroup.AUTOMATION, "폰 조작 에이전트 접근성 허용 앱 차단 앱 화면 캡처"),
    LOCK(SettingsGroup.APP, "앱 잠금 지문 얼굴 비밀번호 보안"),
    SCREEN(SettingsGroup.APP, "화면 테마 어둡게 밝게 다크 모드 글자 크기"),
    USAGE(SettingsGroup.DATA, "사용량 비용 단가 토큰 요금"),
    BACKUP(SettingsGroup.DATA, "백업 복원 불러오기 내보내기 저장"),
    LOG(SettingsGroup.DATA, "오류 기록 로그 문제 공유"),
    ABOUT(SettingsGroup.APP, "보안 안내 키 보관 개인정보");

    /** A search looks through every group; without one only the chosen group is shown. */
    fun matches(query: String, chosen: SettingsGroup?): Boolean {
        val wanted = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (wanted.isEmpty()) return chosen == null || chosen == group
        // Spaces do not count: people write "글자크기" as well as "글자 크기".
        val text = "$words ${group.label}".lowercase()
        val joined = text.replace(" ", "")
        return wanted.all { it in text || it in joined }
    }
}

@Composable
internal fun SettingsFilter(query: String, onQuery: (String) -> Unit, group: SettingsGroup?, onGroup: (SettingsGroup?) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text("설정 찾기") },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Close, contentDescription = "지우기") }
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    if (query.isBlank()) {
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = group == null, onClick = { onGroup(null) }, label = { Text("모두") })
            SettingsGroup.entries.forEach { FilterChip(selected = group == it, onClick = { onGroup(it) }, label = { Text(it.label) }) }
        }
    }
}

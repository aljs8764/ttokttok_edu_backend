package com.ttokttok.adapter.`in`.web.security

import com.ttokttok.adapter.`in`.web.api.INSTITUTION_HEADER
import com.ttokttok.application.port.`in`.MenuAccessQuery
import com.ttokttok.domain.common.ForbiddenException
import com.ttokttok.domain.common.InstitutionId
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.util.UUID

/**
 * SAAS-008 메뉴 그룹에서 끈 메뉴의 API 를 막는다 (웹은 이미 메뉴를 숨기고 화면을 막는다 — 이건 API 를 직접 부르는 경우).
 *
 * - 기관 헤더(X-Institution-Id)가 붙은 요청만 본다. 학부모 /me API·학생앱 기기 API 는 기관 헤더가 없어 대상이 아니다.
 * - 한 메뉴에만 속한 API 만 막는다. 원생·반·교직원·일일 출결처럼 여러 화면과 교사 앱이 함께 쓰는 API 는
 *   메뉴를 꺼도 막지 않는다 (막으면 켜 둔 다른 메뉴가 깨진다).
 * - 인터셉터라 보안 필터 뒤에서 돈다: 인증 안 된 요청은 먼저 401 이 나가고, 메뉴가 꺼졌는지는 알려 주지 않는다.
 */
@Component
class MenuAccessInterceptor(private val menus: MenuAccessQuery) : HandlerInterceptor {

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        val menu = menuKeyFor(request.requestURI.removePrefix(request.contextPath)) ?: return true
        val inst = request.getHeader(INSTITUTION_HEADER)?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return true
        if (menu in menus.disabledMenus(InstitutionId(inst))) {
            throw ForbiddenException("이 기관에서 사용하지 않는 메뉴입니다", "MENU_DISABLED")
        }
        return true
    }

    companion object {
        /** API 경로 접두사 → 메뉴 키(관리자 웹 경로). 가장 긴 접두사가 이긴다 */
        val MENU_APIS: Map<String, String> = mapOf(
            "/api/v1/dashboard" to "/dashboard",
            "/api/v1/timetable" to "/timetable",
            "/api/v1/waitlist" to "/waitlist",
            "/api/v1/attendance/monthly" to "/attendance/monthly",
            "/api/v1/absence-requests" to "/absence-requests",
            "/api/v1/shuttle" to "/shuttle",
            "/api/v1/checkin-qrs" to "/qr-codes",
            "/api/v1/notices" to "/notices",
            "/api/v1/notice-templates" to "/notice-templates",
            "/api/v1/conversations" to "/messages",
            "/api/v1/consult-slots" to "/consults",
            "/api/v1/surveys" to "/surveys",
            "/api/v1/albums" to "/albums",
            "/api/v1/events" to "/events",
            "/api/v1/event-reviews" to "/events",
            "/api/v1/events/calendar" to "/event-calendar",
            "/api/v1/event-templates" to "/event-templates",
            "/api/v1/community" to "/community",
            "/api/v1/invoices" to "/invoices",
            "/api/v1/discount-rules" to "/invoices",
            "/api/v1/refunds" to "/invoices",
            "/api/v1/stats" to "/stats",
            "/api/v1/staff-attendance" to "/staff-attendance",
        )

        /** 메뉴를 꺼도 여는 API. 교사앱 '오늘 할 일'(교직원 공지를 보는 유일한 곳)은 관리자 웹 대시보드를 꺼도 남긴다 */
        private val ALWAYS_OPEN = listOf("/api/v1/dashboard/teacher")

        private val BY_LENGTH = MENU_APIS.entries.sortedByDescending { it.key.length }

        private fun under(path: String, prefix: String) = path == prefix || path.startsWith("$prefix/")

        fun menuKeyFor(path: String): String? =
            if (ALWAYS_OPEN.any { under(path, it) }) null else BY_LENGTH.firstOrNull { under(path, it.key) }?.value
    }
}

@Configuration
class MenuAccessConfig(private val interceptor: MenuAccessInterceptor) : WebMvcConfigurer {
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(interceptor).addPathPatterns("/api/v1/**")
    }
}

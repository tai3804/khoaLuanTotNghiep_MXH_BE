package iuh.fit.adminservice.application.features.report;

import iuh.fit.adminservice.application.exception.AdminServiceErrorCode;
import iuh.fit.adminservice.application.features.report.commands.create_report.CreateReportCommand;
import iuh.fit.adminservice.application.features.report.commands.create_report.CreateReportCommandHandler;
import iuh.fit.adminservice.application.mapper.ReportFeatureMapper;
import iuh.fit.adminservice.domain.entities.ModerationLog;
import iuh.fit.adminservice.domain.entities.SystemConfig;
import iuh.fit.adminservice.domain.enums.ModerationAction;
import iuh.fit.adminservice.domain.enums.ReportReason;
import iuh.fit.adminservice.domain.enums.ReportStatus;
import iuh.fit.adminservice.domain.enums.TargetType;
import iuh.fit.adminservice.domain.repository.ModerationLogRepository;
import iuh.fit.adminservice.domain.repository.ReportRepository;
import iuh.fit.adminservice.domain.repository.SettingsRepository;
import iuh.fit.adminservice.infrastructure.event.ModerationEventPublisher;
import iuh.fit.commonframework.application.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Báo cáo bài viết: ngưỡng tự ẩn")
class CreateReportAutoHideTest {

    private ReportRepository reports;
    private ModerationLogRepository logs;
    private SettingsRepository settings;
    private ModerationEventPublisher publisher;
    private CreateReportCommandHandler handler;
    private final UUID postId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        reports = mock(ReportRepository.class);
        logs = mock(ModerationLogRepository.class);
        settings = mock(SettingsRepository.class);
        publisher = mock(ModerationEventPublisher.class);
        handler = new CreateReportCommandHandler(reports, mock(ReportFeatureMapper.class), publisher, settings, logs);

        when(reports.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(settings.findConfigByKey("max_reports_auto_hide"))
                .thenReturn(Optional.of(SystemConfig.builder().key("max_reports_auto_hide").value("2").build()));
        when(logs.findFirstByTargetTypeAndTargetIdAndActionInOrderByCreatedAtDesc(any(), any(), anyCollection()))
                .thenReturn(Optional.empty());
    }

    private CreateReportCommand report() {
        return CreateReportCommand.builder().reporterId(UUID.randomUUID()).targetType(TargetType.POST)
                .targetId(postId).reason(ReportReason.SPAM).build();
    }

    private void pending(long n) {
        when(reports.countByTargetTypeAndTargetIdAndStatus(TargetType.POST, postId, ReportStatus.PENDING)).thenReturn(n);
    }

    @Test
    @DisplayName("Đủ 2 báo cáo từ 2 tài khoản khác nhau thì bài bị tự ẩn")
    void hidesAtThreshold() {
        pending(2);
        handler.handle(report());
        verify(publisher).publishPostModerated(eq(postId), eq("HIDE_POST"), anyString(), any());
    }

    @Test
    @DisplayName("Mới 1 báo cáo thì chưa ẩn")
    void notBelowThreshold() {
        pending(1);
        handler.handle(report());
        verify(publisher, never()).publishPostModerated(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Cùng một tài khoản báo cáo lần hai khi báo cáo đầu còn chờ thì bị từ chối, không tính thành 2 báo cáo")
    void sameReporterRejected() {
        CreateReportCommand cmd = report();
        when(reports.existsByReporterIdAndTargetTypeAndTargetIdAndStatus(cmd.getReporterId(), TargetType.POST, postId, ReportStatus.PENDING))
                .thenReturn(true);
        BusinessException ex = assertThrows(BusinessException.class, () -> handler.handle(cmd));
        assertEquals(AdminServiceErrorCode.REPORT_ALREADY_SUBMITTED.getMessage(), ex.getMessage());
        verify(reports, never()).save(any());
    }

    @Test
    @DisplayName("Đã bị ẩn và chưa ai khôi phục thì không ẩn lại lần nữa")
    void notHiddenTwice() {
        pending(3);
        when(logs.findFirstByTargetTypeAndTargetIdAndActionInOrderByCreatedAtDesc(any(), any(), anyCollection()))
                .thenReturn(Optional.of(ModerationLog.builder().action(ModerationAction.HIDE_POST).build()));
        handler.handle(report());
        verify(publisher, never()).publishPostModerated(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Sau khi bài được khôi phục, đủ ngưỡng báo cáo mới thì lại tự ẩn")
    void hidesAgainAfterRestore() {
        pending(2);
        when(logs.findFirstByTargetTypeAndTargetIdAndActionInOrderByCreatedAtDesc(any(), any(), anyCollection()))
                .thenReturn(Optional.of(ModerationLog.builder().action(ModerationAction.RESTORE_POST).build()));
        handler.handle(report());
        verify(publisher, times(1)).publishPostModerated(eq(postId), eq("HIDE_POST"), anyString(), any());
    }
}

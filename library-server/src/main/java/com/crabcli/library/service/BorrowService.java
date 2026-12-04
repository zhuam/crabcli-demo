package com.crabcli.library.service;

import com.crabcli.library.auth.LoginUser;
import com.crabcli.library.auth.Role;
import com.crabcli.library.domain.Book;
import com.crabcli.library.domain.BorrowRecord;
import com.crabcli.library.domain.BorrowStatus;
import com.crabcli.library.domain.Reader;
import com.crabcli.library.error.ApiException;
import com.crabcli.library.repo.BookRepository;
import com.crabcli.library.repo.BorrowRepository;
import com.crabcli.library.repo.ReaderRepository;
import com.crabcli.library.repo.ReaderTypeRepository;
import com.crabcli.library.web.dto.BorrowDtos.BorrowRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 借书 / 还书 / 续借业务（BE-B08 / Issue #123、BE-B10 / Issue #125、BE-B11 / Issue #126）：
 * 借出为加载档案 →
 * 规则校验链（顺序契约定稿，见 {@link BorrowRuleValidator}）→ 落借阅行。借期按读者
 * 类型参数化：{@code dueDate = borrowDate + loanWeeks × 7 天}（NORMAL 4 周 / TEACHER
 * 8 周，reader_types PUT 后下一次借出即按新值）。时间列沿 schema 约定存 TEXT ISO-8601
 * UTC：borrowed_at 为借出时刻、due_at 为到期日零点（与 {@link BorrowRecord#dueDate()}
 * 的前 10 字符日期解析一致）。
 * <p>错误码：404 {@code READER_NOT_FOUND} / {@code BOOK_NOT_FOUND}（沿用 #120/#121
 * 同码同语义）；校验链拒绝码见 {@link BorrowRuleValidator}；还书 404
 * {@code BORROW_NOT_FOUND}、非在借再还 409 {@code BORROW_NOT_ACTIVE}。
 * <p>续借入口（BE-B11 / Issue #126）：{@link #renew(int)} 薄委托
 * {@link RenewService}——规则与写路径归续借域，本类保持借出 / 还书域职责单一。
 * 丢失登记 / 赔偿结算入口（BE-B13 / Issue #128）：{@link #markLost(int, BigDecimal)} 与
 * {@link #compensate(int)} 同款薄委托 {@link LostCompensationService}。
 */
@Service
public class BorrowService {

    private final ReaderRepository readerRepository;
    private final BookRepository bookRepository;
    private final ReaderTypeRepository readerTypeRepository;
    private final BorrowRepository borrowRepository;
    private final BorrowRuleValidator validator;
    private final ReservationExpirySweeper sweeper;
    private final RenewService renewService;
    private final LostCompensationService lostCompensationService;

    public BorrowService(ReaderRepository readerRepository, BookRepository bookRepository,
                         ReaderTypeRepository readerTypeRepository, BorrowRepository borrowRepository,
                         BorrowRuleValidator validator, ReservationExpirySweeper sweeper,
                         RenewService renewService, LostCompensationService lostCompensationService) {
        this.readerRepository = readerRepository;
        this.bookRepository = bookRepository;
        this.readerTypeRepository = readerTypeRepository;
        this.borrowRepository = borrowRepository;
        this.validator = validator;
        this.sweeper = sweeper;
        this.renewService = renewService;
        this.lostCompensationService = lostCompensationService;
    }

    /**
     * 借出一本：校验链全过 → 落 status=BORROWED 行，返回创建后的借阅记录。
     * <p>归属钉定（BE-2 / #149）：READER 只能为自己借书——忽略请求体 readerId，一律以
     * token 关联的 {@link LoginUser#readerId()} 加载档案并落账；LIBRARIAN / ADMIN 保持
     * 按请求体任意读者借出的既有行为。归属覆盖在服务层完成，控制器只透传 actor。
     * <p>并发安全（IMP-1 / PR #176 返工）：整个「加载 → 校验 → 写」处于同一事务；
     * SQLite 数据源配置 {@code transaction_mode=IMMEDIATE} 让事务以 {@code BEGIN IMMEDIATE}
     * 取得写锁，串行化并发借出。写入走
     * {@link BorrowRepository#insertIfAvailableAndUnderQuota} 条件写：只有可借副本 &gt; 0
     * 且在借数 &lt; 配额时才落行；0 行受影响说明并发下条件已不成立，按既有 409 契约映射。
     */
    @Transactional
    public BorrowRecord borrow(BorrowRequest request, LoginUser actor) {
        int readerId = resolveReaderId(request.readerId(), actor);
        Reader reader = readerRepository.findById(readerId)
                .orElseThrow(() -> new ApiException("READER_NOT_FOUND", "读者不存在", HttpStatus.NOT_FOUND));
        Book book = bookRepository.findById(request.bookId())
                .orElseThrow(() -> new ApiException("BOOK_NOT_FOUND", "书籍不存在", HttpStatus.NOT_FOUND));

        LocalDate today = LocalDate.now();
        validator.validate(reader, book, today);

        int loanWeeks = readerTypeRepository.findByCode(reader.readerTypeCode())
                .orElseThrow(() -> new ApiException("READER_TYPE_NOT_FOUND", "读者类型不存在",
                        HttpStatus.NOT_FOUND))
                .loanWeeks();
        String dueAt = today.plusWeeks(loanWeeks) + "T00:00:00.000Z";
        int id = borrowRepository.insertIfAvailableAndUnderQuota(
                reader.id(), book.id(), Instant.now().toString(), dueAt);
        if (id == 0) {
            throw rejectWithExistingConflict(readerId, book.id(), today);
        }
        return borrowRepository.findById(id).orElseThrow();
    }

    /**
     * 条件写未命中时的 409 映射：在写事务内重读当前档案并复用校验链——校验链顺序即契约
     * 优先级（配额先于副本），保证返回既有错误码与文案，不新增错误码。
     */
    private ApiException rejectWithExistingConflict(int readerId, int bookId, LocalDate today) {
        Reader currentReader = readerRepository.findById(readerId)
                .orElseThrow(() -> new ApiException("READER_NOT_FOUND", "读者不存在",
                        HttpStatus.NOT_FOUND));
        Book currentBook = bookRepository.findById(bookId)
                .orElseThrow(() -> new ApiException("BOOK_NOT_FOUND", "书籍不存在",
                        HttpStatus.NOT_FOUND));
        validator.validate(currentReader, currentBook, today);
        return new ApiException("NO_AVAILABLE_COPY", "该书籍暂无可借副本", HttpStatus.CONFLICT);
    }

    /**
     * 实际借阅读者：READER 一律取 token 归属（忽略请求体，越权请求静默收权为本人）；
     * 馆员 / 管理员沿用请求体 readerId。READER 账号未关联读者档案（app_users.reader_id
     * 为空，schema 未强制）时无合法归属可落账，按越权拒绝而非 NPE 500。
     */
    private static int resolveReaderId(Integer requestedReaderId, LoginUser actor) {
        if (actor.role() != Role.READER) {
            return requestedReaderId;
        }
        if (actor.readerId() == null) {
            throw new ApiException("FORBIDDEN", "读者账号未关联读者档案", HttpStatus.FORBIDDEN);
        }
        return actor.readerId();
    }

    /**
     * 还书登记（BE-B10 / Issue #125）：在借行（存储 BORROWED，逾期为读时派生态不落库、
     * 照常走本路径）置 returned_at = 当日、status = RETURNED。
     * <p>F4↔F5 衔接：入口先 {@link ReservationExpirySweeper#sweepExpiredHolds()} 惰性
     * 结算（同 {@code ReservationService#cancel} 的「结算先行」惯例，避免把仍记 HELD
     * 的过期保留当占位、递补出双 HELD），再经
     * {@link ReservationExpirySweeper#promoteNextWaiting(int)} 把该书队首 WAITING →
     * HELD 并开 3 天保留窗口——递补语义一处表达，不另写。
     * <p>原子性：{@code @Transactional} 保证「还书落账 + 队列递补」在同一 SQLite 单写
     * 事务内完成，任一步失败整体回滚；SQLite 无 SELECT FOR UPDATE，单写事务本身即
     * reservations 队列选取的锁，并发还书 / 预约操作由单写者串行化。
     * <p>availableCopies 无需手调：口径 SQL（AvailableCopiesService）读时实时派生——
     * 无预约时存储 BORROWED 计数 −1，副本回池（+1）；有预约时 BORROWED −1 与
     * HELD +1 相抵，保留副本不入池。
     * <p>错误码：404 {@code BORROW_NOT_FOUND}；RETURNED / LOST / LOST_PAID 等非在借行
     * 再还 → 409 {@code BORROW_NOT_ACTIVE}。
     */
    @Transactional
    public BorrowRecord returnBook(int borrowId) {
        BorrowRecord record = borrowRepository.findById(borrowId)
                .orElseThrow(() -> new ApiException("BORROW_NOT_FOUND", "借阅记录不存在",
                        HttpStatus.NOT_FOUND));
        if (!BorrowStatus.BORROWED.name().equals(record.status())) {
            throw new ApiException("BORROW_NOT_ACTIVE", "借阅已归还或已失效，不能重复还书",
                    HttpStatus.CONFLICT);
        }
        sweeper.sweepExpiredHolds();
        borrowRepository.markReturned(borrowId, LocalDate.now() + "T00:00:00.000Z");
        sweeper.promoteNextWaiting(record.bookId());
        return borrowRepository.findById(borrowId).orElseThrow();
    }

    /** 续借入口（BE-B11）：薄委托 {@link RenewService}，规则与写路径归续借域。 */
    public BorrowRecord renew(int borrowRecordId, LoginUser actor) {
        return renewService.renew(borrowRecordId, actor);
    }

    /** 丢失登记入口（BE-B13）：薄委托 {@link LostCompensationService}，规则与写路径归赔偿域。 */
    public BorrowRecord markLost(int borrowRecordId, BigDecimal compensationAmount) {
        return lostCompensationService.markLost(borrowRecordId, compensationAmount);
    }

    /** 赔偿结算入口（BE-B13）：薄委托 {@link LostCompensationService}。 */
    public BorrowRecord compensate(int borrowRecordId) {
        return lostCompensationService.compensate(borrowRecordId);
    }
}

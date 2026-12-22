package com.agrihungry.watch.service;

import com.agrihungry.global.exception.BusinessException;
import com.agrihungry.global.exception.ErrorCode;
import com.agrihungry.price.mapper.PriceActualMapper;
import com.agrihungry.price.mapper.PriceActualMapper.TradedPoint;
import com.agrihungry.watch.domain.WatchCommands.GroupCreate;
import com.agrihungry.watch.domain.WatchCommands.ItemDraft;
import com.agrihungry.watch.domain.WatchCommands.ItemPatch;
import com.agrihungry.watch.domain.WatchLimits;
import com.agrihungry.watch.dto.WatchResponses.WatchGroupDetail;
import com.agrihungry.watch.dto.WatchResponses.WatchItem;
import com.agrihungry.watch.mapper.WatchGroupMapper;
import com.agrihungry.watch.mapper.WatchGroupMapper.GeneratedKey;
import com.agrihungry.watch.mapper.WatchGroupMapper.ItemState;
import com.agrihungry.watch.service.WatchCatalog.Resolved;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 관찰 그룹·항목 쓰기(WG-2·WG-4~WG-8). 각 요청은 한 트랜잭션이며, 실패하면 아무것도 남지 않는다(WG-2는 그룹과 첫 항목들이 함께 저장되거나 함께 사라진다). 응답은 커밋 뒤
 * {@link WatchGroupQueryService}가 새 읽기 트랜잭션에서 만든다.
 *
 * <ul>
 *   <li>검사 순서: 본문 검증(400, 컨트롤러) → 그룹 소유(404) → 가격 기능(503, 항목 추가만) → 카탈로그(404) → 개수 제한(409) → 중복(409).
 *   <li>잠금: 그룹 생성은 회원 행을 배타 잠금해 회원별로 직렬화한다(그룹 20개 제한). 그룹을 바꾸는 요청은 그룹 행을 배타 잠금한다(항목 30개 제한, 삭제와의 경합).
 *   <li>중복은 먼저 조회로 거르고, 동시 요청이 유일 키를 어기면 {@link DuplicateKeyException}을 같은 409 코드로 바꾼다.
 *   <li>기준가: 항목을 추가할 때 그 계열의 {@code price_date <= 오늘(KST)}인 가장 최근 {@code TRADED} 행을 저장한다. 없으면 기준가 없이 저장한다. 출하일·메모 수정(WG-7)은 기준가를
 *       바꾸지 않는다.
 *   <li>항목 추가·수정·제거는 그룹의 {@code updated_at}도 갱신한다(WG-1 정렬).
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class WatchGroupCommandService {

    private static final String GROUP_NAME_KEY = "uk_watch_group_member_id_name";
    private static final String ITEM_KEY = "uk_watch_item_group_id_region_id_item_id_ship_date";

    private final WatchGroupMapper groups;
    private final PriceActualMapper actuals;
    private final WatchCatalog catalog;
    private final WatchGroupQueryService queries;
    private final TransactionTemplate tx;
    private final Clock clock;

    /** WG-2. {@code items}가 있으면 가격 기능이 켜져 있어야 한다(꺼져 있으면 503, 그룹도 만들지 않는다). */
    public WatchGroupDetail create(long memberId, GroupCreate command) {
        if (!command.items().isEmpty()) {
            catalog.requirePriceEnabled();
        }
        long groupId = inTransaction(() -> {
            requireActiveMember(memberId);
            List<Resolved> resolved = new ArrayList<>();
            for (ItemDraft draft : command.items()) {
                resolved.add(catalog.resolve(draft.regionCode(), draft.itemId()));
            }
            if (groups.countGroups(memberId) >= WatchLimits.GROUPS_PER_MEMBER) {
                throw new BusinessException(ErrorCode.WATCH_GROUP_LIMIT_EXCEEDED);
            }
            if (groups.selectGroupIdByName(memberId, command.name(), null).isPresent()) {
                throw new BusinessException(ErrorCode.WATCH_GROUP_NAME_DUPLICATED);
            }
            Set<List<Object>> seen = new HashSet<>();
            for (int i = 0; i < resolved.size(); i++) {
                Resolved series = resolved.get(i);
                if (!seen.add(List.of(
                        series.regionId(),
                        series.itemId(),
                        command.items().get(i).shipDate()))) {
                    throw new BusinessException(ErrorCode.WATCH_ITEM_DUPLICATED);
                }
            }
            LocalDateTime now = now();
            GeneratedKey key = new GeneratedKey();
            groups.insertGroup(key, memberId, command.name(), now);
            for (int i = 0; i < resolved.size(); i++) {
                insertItem(
                        memberId, key.getId(), resolved.get(i), command.items().get(i), now);
            }
            return key.getId();
        });
        return queries.detail(memberId, groupId);
    }

    /** WG-4. 같은 이름으로 바꾸면 그대로 성공한다(시각만 갱신). */
    public WatchGroupDetail rename(long memberId, long groupId, String name) {
        inTransaction(() -> {
            lockGroup(memberId, groupId);
            if (groups.selectGroupIdByName(memberId, name, groupId).isPresent()) {
                throw new BusinessException(ErrorCode.WATCH_GROUP_NAME_DUPLICATED);
            }
            groups.updateName(memberId, groupId, name, now());
            return null;
        });
        return queries.detail(memberId, groupId);
    }

    /** WG-5. 항목을 먼저 지운 뒤 그룹을 지운다. 다른 그룹은 건드리지 않는다. */
    public void delete(long memberId, long groupId) {
        inTransaction(() -> {
            lockGroup(memberId, groupId);
            groups.deleteItemsOfGroup(memberId, groupId);
            groups.deleteGroup(memberId, groupId);
            return null;
        });
    }

    /** WG-6. */
    public WatchItem addItem(long memberId, long groupId, ItemDraft draft) {
        long watchItemId = inTransaction(() -> {
            lockGroup(memberId, groupId);
            catalog.requirePriceEnabled();
            Resolved series = catalog.resolve(draft.regionCode(), draft.itemId());
            if (groups.countItems(memberId, groupId) >= WatchLimits.ITEMS_PER_GROUP) {
                throw new BusinessException(ErrorCode.WATCH_ITEM_LIMIT_EXCEEDED);
            }
            if (groups.selectItemIdByKey(memberId, groupId, series.regionId(), series.itemId(), draft.shipDate(), null)
                    .isPresent()) {
                throw new BusinessException(ErrorCode.WATCH_ITEM_DUPLICATED);
            }
            LocalDateTime now = now();
            long id = insertItem(memberId, groupId, series, draft, now);
            groups.touch(memberId, groupId, now);
            return id;
        });
        return queries.item(memberId, groupId, watchItemId);
    }

    /** WG-7. 보낸 필드만 바꾸며 기준가·기준 관측일은 그대로다. */
    public WatchItem updateItem(long memberId, long groupId, long watchItemId, ItemPatch patch) {
        inTransaction(() -> {
            lockGroup(memberId, groupId);
            ItemState state = groups.lockItem(memberId, groupId, watchItemId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.WATCH_ITEM_NOT_FOUND));
            LocalDate shipDate = patch.shipDate() == null ? state.shipDate() : patch.shipDate();
            String label = patch.labelPresent() ? patch.label() : state.label();
            if (!shipDate.equals(state.shipDate())
                    && groups.selectItemIdByKey(
                                    memberId, groupId, state.regionId(), state.itemId(), shipDate, state.id())
                            .isPresent()) {
                throw new BusinessException(ErrorCode.WATCH_ITEM_DUPLICATED);
            }
            if (shipDate.equals(state.shipDate()) && Objects.equals(label, state.label())) {
                return null;
            }
            LocalDateTime now = now();
            groups.updateItem(memberId, groupId, watchItemId, shipDate, label, now);
            groups.touch(memberId, groupId, now);
            return null;
        });
        return queries.item(memberId, groupId, watchItemId);
    }

    /** WG-8. */
    public void removeItem(long memberId, long groupId, long watchItemId) {
        inTransaction(() -> {
            lockGroup(memberId, groupId);
            if (groups.deleteItem(memberId, groupId, watchItemId) == 0) {
                throw new BusinessException(ErrorCode.WATCH_ITEM_NOT_FOUND);
            }
            groups.touch(memberId, groupId, now());
            return null;
        });
    }

    private long insertItem(long memberId, long groupId, Resolved series, ItemDraft draft, LocalDateTime now) {
        LocalDate today = WatchPriceReader.today(clock);
        // previousTraded는 before 미만이라 하루를 더한다: price_date <= 오늘(KST)인 가장 최근 TRADED 행.
        TradedPoint base = actuals.previousTraded(series.regionId(), series.itemId(), today.plusDays(1))
                .orElse(null);
        GeneratedKey key = new GeneratedKey();
        int inserted = groups.insertItem(
                key,
                memberId,
                groupId,
                series.regionId(),
                series.itemId(),
                draft.shipDate(),
                draft.label(),
                base == null ? null : base.price(),
                base == null ? null : base.date(),
                now);
        if (inserted != 1) {
            throw new BusinessException(ErrorCode.WATCH_GROUP_NOT_FOUND);
        }
        return key.getId();
    }

    private void lockGroup(long memberId, long groupId) {
        if (groups.lockOwned(memberId, groupId).isEmpty()) {
            throw new BusinessException(ErrorCode.WATCH_GROUP_NOT_FOUND);
        }
    }

    /** 인증 필터가 이미 활성 회원만 통과시키지만, 탈퇴와 경합하면 잠금 안에서 다시 본다(챌린지 참여와 같다). */
    private void requireActiveMember(long memberId) {
        if (!"ACTIVE".equals(groups.lockMember(memberId).orElse(null))) {
            throw new BusinessException(ErrorCode.AUTH_UNAUTHORIZED);
        }
    }

    private <T> T inTransaction(Supplier<T> work) {
        try {
            return tx.execute(status -> work.get());
        } catch (DuplicateKeyException e) {
            throw duplicate(e);
        }
    }

    /** 동시 요청이 유일 키를 어겼다. 어느 키인지 보고 계약의 409 코드로 바꾼다. */
    static RuntimeException duplicate(DuplicateKeyException e) {
        String message = String.valueOf(e.getMostSpecificCause().getMessage());
        if (message.contains(GROUP_NAME_KEY)) {
            return new BusinessException(ErrorCode.WATCH_GROUP_NAME_DUPLICATED);
        }
        if (message.contains(ITEM_KEY)) {
            return new BusinessException(ErrorCode.WATCH_ITEM_DUPLICATED);
        }
        return e;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}

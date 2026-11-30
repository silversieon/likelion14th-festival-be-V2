# LLD-0010: orders.booth_id 반정규화와 부스 주문 조회 전환

| 항목 | 내용 |
|---|---|
| 상태 | 구현 완료 |
| 작성일 | 2026-11-30 |
| 작성자 | 코딩 에이전트 (Claude) |
| 관련 이슈 | [#27](https://github.com/silversieon/likelion14th-festival-be-V2/issues/27) |
| 관련 ADR | [ADR-0008](../adr/ADR-0008-order-booth-id-denormalization.md) — 옵션 2 승인 (2026-11-30) |
| 작업 갈래 | ③ 성능 개선 |
| 관련 도메인 | order |

## 1. 개요 및 범위

주문 500만 건에서 부스 관리자용 주문 API 5종이 무너졌다. 원인은 부스 소속을 `orders → order_items → booth_menu` 3단계 조인으로 판별하는 구조다. `orders`에 `booth_id`를 두고, 목록·매출 쿼리가 이 컬럼과 복합 인덱스만 쓰게 바꾼다.

- 범위
  - `V24__add_booth_id_to_orders.sql`: 컬럼(nullable) 추가, 구간별 백필, FK, 인덱스 4개
  - `Order.booth` 매핑. 주문 생성 시 부스를 저장한다(`OrderMapper`, `OrderProcessor`)
  - `OrderRepository`의 부스 조회 쿼리 8개를 `o.booth.id`로 바꾼다: 목록 4개, 매출 응답 2개, 매출 합계 2개
- 범위 밖: 응답 계약 변경, NOT NULL 전환, 주문 생성 시 메뉴의 부스 소속 검증(policy 부록 #1, 별도 이슈)

### 현재 상태 (Before)

| API | 쿼리 | 500만 건 |
|---|---|---|
| 대기·조리·완료·취소 목록 | `FROM OrderItem oi JOIN oi.order o JOIN oi.boothMenu bm WHERE bm.booth.id = :boothId … DISTINCT` | 단독 0.15 s, p95 5.0~5.3 s, 실패 48~67% |
| 부스 매출 | `FROM Order o WHERE … EXISTS (SELECT 1 FROM OrderItem oi JOIN oi.boothMenu bm WHERE oi.order = o AND bm.booth.id = :boothId)` | 단독 0.15 s, p95 5.4 s, 실패 43.5% |

## 2. 데이터 모델

### 2.1 대상 엔티티

`Order`에 다음 필드를 추가한다.

```java
@ManyToOne(fetch = FetchType.LAZY)
@JoinColumn(name = "booth_id")
private Booth booth;
```

`@Builder`로 생성할 때 넣는다. 생성 이후에는 바뀌지 않는다(setter 없음).

### 2.2 컬럼 정의

| 컬럼 | 타입 | 제약 | 의미 |
|---|---|---|---|
| `orders.booth_id` | BIGINT | NULL 허용, FK → `booth.id` | 주문이 속한 부스. 주문 생성 경로(`/api/booths/{boothId}/orders`)의 부스 |

### 2.3 비즈니스 규칙 / 불변식

- **R1** 한 주문은 한 부스에 속한다. 생성 시 정해지고 바뀌지 않는다(데이터로 확인: 여러 부스에 걸친 주문 0건).
- **R2** 기존 주문의 `booth_id`는 그 주문 항목의 `booth_menu.booth_id`다. 항목이 없는 옛 주문 14건은 NULL로 남는다. 이 주문들은 지금도 부스 목록에 나오지 않으므로 동작이 같다.
- **R3** 목록의 정렬 순서는 기존과 같다. 대기·조리는 오름차순, 완료·취소는 내림차순이다. 다만 tie-breaker `o.id`를 명시한다. 커서 조건 `(정렬키, id)`와 일치시키기 위함이다(policy 5.5).
- **R4** 응답 필드·페이지 크기·커서 형식은 그대로다.

## 3. 클래스 / 시그니처 정의

### 3.2 Service / Processor / Mapper

```java
// OrderMapper — 부스 인자 추가
public Order createOrderFromOrderCreateRequest(OrderCreateRequest request, Booth booth);

// OrderProcessor.processOrder — 이미 조회한 booth를 넘긴다
Order order = orderMapper.createOrderFromOrderCreateRequest(request, booth);
```

### 3.3 Repository

시그니처는 그대로 두고 쿼리만 바꾼다.

```java
// 대기 (조리·완료·취소도 같은 형태, 정렬 키만 다름)
SELECT new …WaitingOrderResponse(o.id, o.tableNumber, o.numOfPeople, o.customerName,
                                  o.customerPhoneNumber, o.createdAt, o.totalOrderPrice)
FROM Order o
WHERE o.booth.id = :boothId
  AND o.orderStatus = WAITING
  AND (:lastCreatedAt IS NULL OR o.createdAt > :lastCreatedAt
       OR (o.createdAt = :lastCreatedAt AND o.id > :lastOrderId))
ORDER BY o.createdAt ASC, o.id ASC
LIMIT :sizePlusOne

// 매출
SELECT new …SalesResponse(SUM(o.totalOrderPrice)) FROM Order o
WHERE o.booth.id = :boothId AND o.orderStatus = COMPLETED
  [AND o.completedAt >= :startDate AND o.completedAt < :endDate]
```

| 메서드 | 정렬 / 조건 |
|---|---|
| `findWaitingOrdersByBoothId` | `createdAt ASC, id ASC` |
| `findCookingOrdersByBoothId` | `modifiedAt ASC, id ASC` |
| `findCompletedOrdersByBoothIdAndDateAndKeyword` | `completedAt DESC, id DESC` (날짜·키워드 조건 그대로) |
| `findCanceledOrdersByBoothIdAndDateAndKeyword` | `canceledAt DESC, id DESC` (날짜·키워드 조건 그대로) |
| `findCompletedOrderTotalAmountByBoothId` / `…AndDate` | `SalesResponse` 반환, 기간 조건 그대로 |
| `findTotalSalesByBoothId` / `…AndDateBetween` | `Long` 반환, 기간 조건 그대로 |

## 4. 패키지 / 클래스 구조

```
domain/order/entity/Order.java                   (booth 필드)
domain/order/mapper/OrderMapper.java             (부스 인자)
domain/order/service/processor/OrderProcessor.java
domain/order/repository/OrderRepository.java     (쿼리 8개)
db/migration/V24__add_booth_id_to_orders.sql
```

## 5. 시퀀스 흐름

```
POST /api/booths/{boothId}/orders
 └ OrderProcessor.processOrder
    ├ booth = boothRepository.findById(boothId)          (기존)
    ├ order = orderMapper.createOrderFromOrderCreateRequest(request, booth)   ← booth_id 저장
    └ save

GET /api/orders/waiting
 └ orders 인덱스 (booth_id, order_status, created_at) range → 21행 → 응답
```

## 6. API 명세

변경 없음 (`docs/api-spec` 주문 API 계약 유지).

## 7. 영속성 / 스키마 변경

### 7.1 마이그레이션 `V24__add_booth_id_to_orders.sql`

```sql
ALTER TABLE orders ADD COLUMN booth_id BIGINT NULL, ALGORITHM = INSTANT;

-- 백필: 주문 id 50만 구간씩 (한 문장으로 500만 행을 바꾸지 않는다)
UPDATE orders o
JOIN (SELECT oi.order_id, MIN(bm.booth_id) AS booth_id
      FROM order_items oi JOIN booth_menu bm ON bm.id = oi.booth_menu_id
      WHERE oi.order_id BETWEEN 1 AND 500000
      GROUP BY oi.order_id) x ON x.order_id = o.id
SET o.booth_id = x.booth_id;
-- … 500001~1000000, …, 5000001~5500000 (11개 구간)
-- 빈 DB(테스트·신규 환경)에서는 각 문장이 0행을 바꾸고 끝난다

ALTER TABLE orders
  ADD CONSTRAINT fk_orders_booth FOREIGN KEY (booth_id) REFERENCES booth (id),
  ADD INDEX idx_orders_booth_status_created   (booth_id, order_status, created_at),
  ADD INDEX idx_orders_booth_status_modified  (booth_id, order_status, modified_at),
  ADD INDEX idx_orders_booth_status_completed (booth_id, order_status, completed_at),
  ADD INDEX idx_orders_booth_status_canceled  (booth_id, order_status, canceled_at);
```

- 구간 상한 550만은 현재 최대 id(5,027,869)를 덮는다. 그 이후 주문은 애플리케이션이 생성 시 채운다.
- 인덱스 끝에는 InnoDB가 PK(`id`)를 붙이므로 tie-breaker까지 인덱스로 처리된다.

### 7.2 백필 / 롤백

- 백필 시간 예상: 그림자 테이블 프로토타입 2분 9초 + 인덱스 4개. 실제 시간은 13.4에 기록한다.
- 롤백: 쿼리 8개를 원복하고, `DROP INDEX` 4개 + `DROP FOREIGN KEY` + `DROP COLUMN`을 새 마이그레이션으로 추가한다.
- 이번 마이그레이션 뒤 대량 적재 도구(LLD-0006)는 `orders` 적재 시 `booth_id`를 채우지 않는다. **후속: 생성기에 `booth_id` 열을 추가하거나, 적재 후 같은 백필 UPDATE를 실행한다** (14장).

### 7.3 ERD 갱신

- [x] `erd-0002` 1.1(V24)·3.4(`orders.booth_id`)·5.1(인덱스 4개)을 갱신하고, "orders에는 booth_id가 없다" 경고를 해소 표시한다

## 8. 인덱스 / 쿼리 설계

### 8.1 대상 쿼리 — 3.3

### 8.2 실행 계획 비교

| 쿼리 | Before | After (프로토타입) |
|---|---|---|
| 대기 목록 | booth_menu 13 → order_items 18,302행 → orders PK 18,302회 → 중복 제거·정렬, 281 ms | `(booth_id, status, created_at)` covering lookup **21행** → orders PK 21회, **0.19 ms** |
| 부스 매출 | orders 전체 COMPLETED + EXISTS 3단계 조인 | `(booth_id, status, …)` range — 부스의 완료 주문만 |

### 8.3 추가 인덱스와 쓰기 비용

| 인덱스 | 쓰는 쿼리 | 갱신되는 쓰기 |
|---|---|---|
| `idx_orders_booth_status_created` | 대기 목록 | 주문 생성, 상태 변경(order_status) |
| `idx_orders_booth_status_modified` | 조리 목록 | 주문 생성, **모든 수정(modified_at)** |
| `idx_orders_booth_status_completed` | 완료 목록, 매출(날짜) | 주문 생성, 상태 변경, 완료 |
| `idx_orders_booth_status_canceled` | 취소 목록 | 주문 생성, 상태 변경, 취소 |

**느려지는 쓰기 경로**: 주문 생성 INSERT(인덱스 4개 추가)와 상태 변경 UPDATE다. 구현 후 주문 생성 API 응답시간으로 확인한다.

## 9. 데이터 생성 스펙

해당 없음 (LLD-0006 5단계 데이터 그대로).

## 10. 캐싱 / Read Model

해당 없음.

## 11. 트랜잭션 / 동시성

- 생성 트랜잭션은 그대로다. 컬럼 하나를 더 쓸 뿐이다.
- 마이그레이션은 앱 기동 시 Flyway가 한다. 3대가 동시에 떠도 Flyway 잠금으로 1대만 실행한다. 백필 동안 나머지 2대는 대기한다.

## 12. 예외 및 에러 정책

변경 없음.

## 13. 테스트 계획

### 13.1 단위 테스트

| # | 대상 | 동작 |
|---|---|---|
| U1 | `OrderMapper.createOrderFromOrderCreateRequest` | 넘긴 부스가 `Order.booth`에 들어간다 |

### 13.2 통합 테스트 (Testcontainers, `OrderRepositoryIntegrationTest`)

**주문 항목 없이 `booth_id`만 있는 주문**으로 검증한다. 3단계 조인을 쓰는 옛 쿼리로는 이 주문이 하나도 나오지 않으므로, 조회가 `booth_id`를 쓴다는 것을 고정한다.

| # | 동작 |
|---|---|
| I1 | 대기 목록은 그 부스의 WAITING 주문만, `createdAt` 오름차순으로, 커서 다음부터 준다 (다른 부스·다른 상태 제외) |
| I2 | 조리 목록은 그 부스의 COOKING 주문만 `modifiedAt` 오름차순으로 준다 |
| I3 | 완료 목록은 그 부스의 COMPLETED 주문만 `completedAt` 내림차순으로 주고, 날짜·키워드 조건을 지킨다 |
| I4 | 취소 목록은 그 부스의 CANCELED 주문만 `canceledAt` 내림차순으로 준다 |
| I5 | 매출 4개 메서드는 그 부스의 COMPLETED 금액만 더하고, 기간 조건을 지킨다 |
| I6 | 같은 정렬 시각을 가진 주문들이 페이지 경계에서 누락·중복 없이 이어진다 (`id` tie-breaker) |

### 13.3 분산 환경 검증

- 3대 동시 기동 시 V24가 1회만 적용되는지 확인하고, 마이그레이션 시간을 기록한다
- Nginx로 새 주문을 만들면 `booth_id`가 저장되고 대기 목록에 즉시 나오는지 확인한다

### 13.4 성능 측정

| 측정 | Before | After |
|---|---|---|
| 대기·완료·매출 단독 쿼리 | 0.15 s | 0.15 ms / 0.02 s / 0.02 s |
| Gatling 주문 5종 p95·실패율 | 5,051~5,428 ms / 43.5~67.1% | 8 / 9 / 15 / 10 / 14 ms (상세 ADR-0008) |
| 회귀 — 통계 9종 | 100만 After | p95 9~41 ms, 실패율 0% |
| V24 실행 시간 | — | 7분 44초 |

13.3 결과: V24는 1회만 적용됐다(app-03). 새 주문에 `booth_id`가 저장됐고, 커서로 끝까지 넘겨도 누락·중복이 없었다 (ADR-0008 "분산 환경 검증").

## 14. 미해결 질문

- ~~대량 적재 도구(LLD-0006)가 `booth_id`를 채우도록 고칠지, 적재 후 백필 UPDATE로 충분할지 정해야 한다.~~ → **해결 (#33)**: 생성기가 `orders` TSV 마지막 열에 `booth_id`를 쓰고, 적재기·검증기(V19)가 이를 다룬다.
- `booth_id` NOT NULL 전환은 항목 없는 옛 주문 14건 처리 방침이 정해진 뒤에 한다.

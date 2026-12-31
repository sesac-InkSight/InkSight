-- available_usd의 뜻을 "입력한 때에 남아 있던 금액"에서 "이미 쓴 금액까지 더한 총금액"으로 바꾼다.
-- 남은 금액 = available_usd - ai_usage에 쌓인 금액 전체. 입력하기 전에 쓴 금액을 더해 두어 화면의 남은 금액이 달라지지 않게 한다.
-- 시연용 더미데이터는 쓴 돈이 아니므로 뺀다.
update ai_budget set available_usd = available_usd + (
    select coalesce(sum(u.cost_usd), 0) from ai_usage u
    where u.created_at < ai_budget.created_at and (u.ai_model is null or u.ai_model not like '%(시연용)'));

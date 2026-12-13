CREATE TRIGGER IF NOT EXISTS accounts_single_user_insert
BEFORE INSERT ON accounts
WHEN NEW.id IS NULL OR NEW.id != 1
BEGIN
    SELECT RAISE(ABORT, 'only single account with id = 1 is allowed');
END;

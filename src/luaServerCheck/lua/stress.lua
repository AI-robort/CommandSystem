-- 所有账号加载相同文件。两个 Ref 共享此页的 local，私有字段只属于当前 Ref。
local pageOwner = 0
local pageCount = 0
local pageSum = 0
refOwner = 0
refCount = 0

function work(owner, lane, seq)
    local tag = owner * 10 + lane
    if refOwner == 0 then refOwner = tag end
    assert(refOwner == tag and refCount == seq - 1, "private state before sleep")
    local nonce = tag * 1000 + seq
    local reply = stress.enter(owner, lane, seq, nonce)
    assert(reply == nonce, "wrong host response")
    flow.sleep(2 + nonce % 3)
    stress.resumed(owner, lane, seq, nonce)
    assert(refOwner == tag and refCount == seq - 1, "private state after sleep")
    refCount = refCount + 1

    if pageOwner == 0 then pageOwner = owner end
    assert(pageOwner == owner, "page local belongs to another account")
    pageCount = pageCount + 1
    pageSum = pageSum + nonce
    return nonce, refOwner, refCount, pageOwner, pageCount
end

function readPage()
    return pageOwner, pageCount, pageSum, refOwner, refCount
end

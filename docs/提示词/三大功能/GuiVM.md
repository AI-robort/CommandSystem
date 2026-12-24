# GuiVM

## 帧入口

GuiVM 从外部接收两种帧。邮箱帧由每个界面在内部管理。

- **渲染帧**用于驱动界面绘制。
- **操作帧**将输入和键封装在一起。GuiVM 将整个操作帧交给当前界面的最上层渲染层。

GuiVM 不单独提供传键入口，也不负责识别手势。具体手势由[数据库方法](数据库.md#手势与界面输入)定义和解析。

## 邮箱帧与 Lua

每层先收 [`MailFrame`](../../../src/main/java/org/blackhuhu/commandsystem/api/gui_vm/MailFrame.java)，再绘制。同步 `send` 发出的消息可由上层当帧接收，下层下一帧接收。同键消息先进先出，`peek` 查看副本，`take` 取走一条。再次轮到发送层之前，清除该层上轮未被消费的消息。

需要从 Lua 发信时，渲染层在自己的回调中调用 `mailFrame.getSender()` 一次，将结果登记到该界面 [Ref 的私有函数表](../下级方法/lua.md#ref-私有函数)。脚本可在导入的子页中调用同一入口。

```lua
function showDetail(name)
    mail.send("popup.open", { title = name })
end
```

`mail.send` 只接收消息键和数据表。成功入队返回零个值，不等待接收层。参数错误或来源失效时可用 `pcall` 处理。渲染线程再次处理发送层时，先清理上轮消息，再投递队列中的副本，最后调用该层的 `receiveMail` 和 `render`。投递后才开始计算一轮有效期。关闭界面时释放其运行实例，旧发送函数不能改投其他界面。

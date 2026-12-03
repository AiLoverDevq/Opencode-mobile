.class public final Ldev/openport/harness/console/ConsoleLabel;
.super Ljava/lang/Object;
.implements LA1/f;

.field private final title:Ljava/lang/String;

.method public constructor <init>(Ljava/lang/String;)V
    .locals 0
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    iput-object p1, p0, Ldev/openport/harness/console/ConsoleLabel;->title:Ljava/lang/String;
    return-void
.end method

.method public final d(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
    .locals 1
    iget-object v0, p0, Ldev/openport/harness/console/ConsoleLabel;->title:Ljava/lang/String;
    check-cast p2, LG/p;
    invoke-static {v0, p2}, Ldev/openport/harness/console/ConsoleUi;->text(Ljava/lang/String;LG/p;)V
    sget-object v0, Ln1/l;->a:Ln1/l;
    return-object v0
.end method

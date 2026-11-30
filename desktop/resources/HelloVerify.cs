// Windows Hello 验证辅助程序（.NET Framework 4.x）
//
// 为什么用 C# 而不是在 Kotlin 里 JNA 调 COM：
// Windows Hello 的 API 是 WinRT 的，JVM 侧要手写 IUnknown vtable，很容易出错。
// .NET Framework 原生支持 WinRT 投影，几行就能调通。
//
// 退出码约定：
//   0 = 验证通过
//   1 = 用户取消 / 验证失败 / 需要重试
//   2 = 这台机器不支持 Hello（或没配置）
//   3 = 其他错误

using System;
using Windows.Security.Credentials.UI;

public class HelloVerify
{
    public static int Main(string[] args)
    {
        try
        {
            string message = args.Length > 0 ? args[0] : "验证身份以解锁密码库";

            // 检查可用性
            var avail = UserConsentVerifier.CheckAvailabilityAsync().GetAwaiter().GetResult();
            Console.Out.WriteLine("AVAIL:" + avail);

            if (avail != UserConsentVerifierAvailability.Available)
            {
                return 2;
            }

            // 弹出系统级 Hello 对话框
            var result = UserConsentVerifier.RequestVerificationAsync(message)
                .GetAwaiter().GetResult();

            Console.Out.WriteLine("RESULT:" + result);
            Console.Out.Flush();

            return result == UserConsentVerificationResult.Verified ? 0 : 1;
        }
        catch (Exception e)
        {
            Console.Error.WriteLine("ERROR:" + e.GetType().Name + ":" + e.Message);
            return 3;
        }
    }
}
